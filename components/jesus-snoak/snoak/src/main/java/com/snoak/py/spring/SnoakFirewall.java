package com.snoak.py.spring;

import com.snoak.py.NetPolicy.Cidr;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Built-in firewall and admission gate for the REST endpoint ({@code snoak.python.firewall.*}). It is the first filter
 * on the endpoint and decides before the body is read, so refused traffic costs neither parsing nor interpreter time.
 * In order:
 * <ol>
 *   <li>resolve the client: the socket peer, or the {@code X-Forwarded-For} hop next to it when the peer is a
 *       {@code trusted-proxies} address (the resolved client is what the firewall and the IPS see);</li>
 *   <li>firewall: {@code deny-cidrs} then {@code allow-cidrs} (403);</li>
 *   <li>IPS admission ({@link SecurityGuard#admit}): banned clients (403) and clients over their rate budget (429);</li>
 *   <li>firewall: only {@code POST} (405), an {@code Origin} header only from {@code allowed-origins} (403), only
 *       {@code application/json} bodies (415), never both {@code Content-Length} and {@code Transfer-Encoding} (400);</li>
 *   <li>API key ({@code X-Snoak-Key}, when {@code snoak.python.web.api-key} is set): a miss is an IPS strike (401);</li>
 *   <li>firewall: at most {@code max-concurrent-per-client} requests in flight per client (429).</li>
 * </ol>
 * Admission and the key check run even with the firewall disabled. Every refusal is an IDS event
 * ({@link SecurityGuard#recentEvents()}). Malformed rules fail at startup, not at request time.
 */
final class SnoakFirewall extends OncePerRequestFilter {
    /** Request attribute holding the resolved client address. */
    static final String CLIENT_ATTRIBUTE = SnoakFirewall.class.getName() + ".client";
    /** Request attribute set once admission and the key check passed, so {@link PythonController} does not repeat them. */
    static final String GATED_ATTRIBUTE = SnoakFirewall.class.getName() + ".gated";

    /** Only this many rightmost {@code X-Forwarded-For} hops are considered: those are the ones our proxies appended. */
    static final int MAX_FORWARDED_HOPS = 20;

    private static final Pattern V4_WITH_PORT = Pattern.compile("((?:\\d{1,3}\\.){3}\\d{1,3}):\\d{1,5}");
    private static final Pattern V6_BRACKETED = Pattern.compile("\\[([0-9a-fA-F:.%A-Za-z]{1,64})\\](?::\\d{1,5})?");

    private final PythonProperties.Firewall cfg;
    private final PythonProperties.Web web;
    private final SecurityGuard guard;
    private final List<Cidr> allow;
    private final List<Cidr> deny;
    private final List<Cidr> trusted;
    private final Set<String> origins;
    private final ConcurrentHashMap<String, Integer> inFlight = new ConcurrentHashMap<>();

    SnoakFirewall(PythonProperties props, SecurityGuard guard) {
        this.cfg = props.getFirewall();
        this.web = props.getWeb();
        this.guard = guard;
        this.allow = parse(cfg.getAllowCidrs());
        this.deny = parse(cfg.getDenyCidrs());
        this.trusted = parse(cfg.getTrustedProxies());
        List<String> o = new ArrayList<>();
        for (String s : cfg.getAllowedOrigins()) o.add(normalizeOrigin(s));
        this.origins = Set.copyOf(o);
    }

    /** The client a request is attributed to: set by the firewall, else the socket peer. */
    static String clientOf(HttpServletRequest req) {
        return req.getAttribute(CLIENT_ATTRIBUTE) instanceof String s ? s : req.getRemoteAddr();
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest req, @NonNull HttpServletResponse res, @NonNull FilterChain chain)
            throws ServletException, IOException {
        String client = resolveClient(req);
        req.setAttribute(CLIENT_ATTRIBUTE, client);
        boolean fw = cfg.isEnabled();

        if (fw) {
            InetAddress ip = literal(client);
            if (ip == null || matches(deny, ip) || (!allow.isEmpty() && !matches(allow, ip))) {
                drop(res, client, 403, "FIREWALL_DENY", "address not permitted", "forbidden");
                return;
            }
        }
        // Counted before the cheap protocol checks below, so junk requests use up the client's budget too.
        switch (guard.admit(client)) {
            case BANNED -> { writeError(res, 403, "forbidden"); return; }
            case RATE_LIMITED -> { res.setHeader("Retry-After", "60"); writeError(res, 429, "too many requests"); return; }
            default -> { }
        }
        if (fw) {
            if (!"POST".equals(req.getMethod())) {
                res.setHeader("Allow", "POST");
                drop(res, client, 405, "FIREWALL_METHOD", "method " + req.getMethod(), "method not allowed");
                return;
            }
            String origin = req.getHeader("Origin");
            if (origin != null && !origins.contains(normalizeOrigin(origin))) {
                drop(res, client, 403, "FIREWALL_ORIGIN", "origin not allowed", "forbidden");
                return;
            }
            if (cfg.isRequireJson() && !isJson(req.getContentType())) {
                drop(res, client, 415, "FIREWALL_CONTENT_TYPE", "not application/json", "content type must be application/json");
                return;
            }
            if (req.getHeader("Transfer-Encoding") != null && req.getHeader("Content-Length") != null) {
                drop(res, client, 400, "FIREWALL_SMUGGLING", "both Content-Length and Transfer-Encoding", "invalid request");
                return;
            }
        }
        if (!PythonController.authorized(web, req.getHeader("X-Snoak-Key"))) {
            guard.strike(client, "AUTH_FAILURE", "invalid or missing key");
            writeError(res, 401, "unauthorized");
            return;
        }
        req.setAttribute(GATED_ATTRIBUTE, Boolean.TRUE);
        if (!fw) { chain.doFilter(req, res); return; }

        if (!acquire(client)) {
            res.setHeader("Retry-After", "1");
            drop(res, client, 429, "FIREWALL_CONCURRENCY", "too many requests in flight", "too many concurrent requests");
            return;
        }
        try {
            chain.doFilter(req, res);
        } finally {
            // An idle client's entry is removed, so the table only holds clients with requests in flight.
            inFlight.computeIfPresent(client, (k, v) -> v <= 1 ? null : v - 1);
        }
    }

    private boolean acquire(String client) {
        boolean[] ok = {false};
        inFlight.compute(client, (k, v) -> {
            int c = v == null ? 0 : v;
            if (c >= cfg.getMaxConcurrentPerClient()) return v;
            ok[0] = true;
            return c + 1;
        });
        return ok[0];
    }

    int inFlightClients() { return inFlight.size(); }

    /**
     * Walks the rightmost {@link #MAX_FORWARDED_HOPS} {@code X-Forwarded-For} hops from the right, skipping trusted
     * proxies; the first other hop is the client. Hops further left were written by the client and are never looked
     * at, so padding the header cannot move attribution. An unparsable hop stops the walk at the proxy that reported
     * it. Hostnames are never resolved.
     */
    private String resolveClient(HttpServletRequest req) {
        String peer = req.getRemoteAddr();
        InetAddress peerIp = literal(peer);
        String client = canonical(peer, peerIp);
        if (trusted.isEmpty() || peerIp == null || !matches(trusted, peerIp)) return client;
        List<String> hops = new ArrayList<>();
        for (String h : Collections.list(req.getHeaders("X-Forwarded-For"))) {
            for (String part : h.split(",", -1)) hops.add(part.trim());
        }
        int from = Math.max(0, hops.size() - MAX_FORWARDED_HOPS);
        for (int i = hops.size() - 1; i >= from; i--) {
            InetAddress hop = literal(hops.get(i));
            if (hop == null) return client;
            client = canonical(hops.get(i), hop);
            if (!matches(trusted, hop)) return client;
        }
        return client;
    }

    private void drop(HttpServletResponse res, String client, int status, String type, String detail, String message)
            throws IOException {
        guard.event(client, type, detail);
        writeError(res, status, message);
    }

    /** Writes a {@code RunResponse}-shaped JSON error with the endpoint's security headers. */
    static void writeError(HttpServletResponse res, int status, String message) throws IOException {
        res.setStatus(status);
        applySecurityHeaders(res);
        res.setContentType("application/json");
        res.setCharacterEncoding("UTF-8");
        res.getOutputStream().write(("{\"output\":\"\",\"globals\":{},\"error\":\"" + message + "\",\"errorLine\":null}")
                .getBytes(StandardCharsets.UTF_8));
    }

    static void applySecurityHeaders(HttpServletResponse res) {
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Referrer-Policy", "no-referrer");
    }

    private static boolean isJson(String contentType) {
        if (contentType == null) return false;
        String base = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return base.equals("application/json");
    }

    private static String normalizeOrigin(String o) {
        String t = o.trim().toLowerCase(Locale.ROOT);
        return t.endsWith("/") ? t.substring(0, t.length() - 1) : t;
    }

    private static List<Cidr> parse(List<String> cidrs) {
        List<Cidr> out = new ArrayList<>();
        for (String c : cidrs) {
            // A bare address means that single host.
            String t = c.trim();
            if (t.indexOf('/') < 0) t = t + (t.indexOf(':') >= 0 ? "/128" : "/32");
            out.add(Cidr.parse(t));
        }
        return List.copyOf(out);
    }

    private static boolean matches(List<Cidr> rules, InetAddress ip) {
        for (Cidr c : rules) if (c.contains(ip)) return true;
        return false;
    }

    /**
     * Parses an IP literal without DNS; accepts {@code a.b.c.d:port} and {@code [v6]:port} as some proxies write them.
     * IPv4-mapped IPv6 becomes the IPv4 address. Null when not a literal.
     */
    static InetAddress literal(String s) {
        if (s == null) return null;
        String t = s.trim();
        Matcher m;
        if ((m = V6_BRACKETED.matcher(t)).matches()) t = m.group(1);
        else if ((m = V4_WITH_PORT.matcher(t)).matches()) t = m.group(1);
        int zone = t.indexOf('%');
        if (zone >= 0) t = t.substring(0, zone);
        if (!Cidr.isIpLiteral(t)) return null;
        try {
            return InetAddress.getByName(t);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** One spelling per address, so {@code ::1} and {@code 0:0:0:0:0:0:0:1} share IPS state. */
    private static String canonical(String raw, InetAddress ip) {
        return ip == null ? raw : ip.getHostAddress();
    }
}
