package com.snoak.py.spring;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Request-level defences for the REST endpoint.
 * <ul>
 *   <li><b>IDS</b>: every suspicious event (auth failure, vaccine hit, rate limit, ban) is logged and kept in a bounded
 *       in-memory ring buffer ({@link #recentEvents()}). Script source is never logged.</li>
 *   <li><b>IPS</b>: clients are rate limited, and banned for a while after repeated strikes.</li>
 *   <li><b>Vaccine</b>: submitted source is scanned for known-malicious signatures before it reaches the interpreter.</li>
 * </ul>
 * Clients are identified by the address {@link SnoakFirewall} resolves: the socket peer, or the forwarded client when
 * the peer is a configured trusted proxy. State is bounded and fails
 * closed: when the tracking table is full of live entries, new clients are rate limited.
 */
public class SecurityGuard {
    public enum Verdict { ALLOW, RATE_LIMITED, BANNED }

    public record Event(Instant at, String client, String type, String detail) {}

    private static final System.Logger LOG = System.getLogger(SecurityGuard.class.getName());
    private static final int MAX_EVENTS = 500;

    private record Signature(String name, Pattern pattern) {}

    /** Built-in signatures: bounded quantifiers only, so scanning is linear in the source length. */
    private static final List<Signature> BUILTIN = List.of(
            new Signature("dynamic-import", Pattern.compile("__import__")),
            new Signature("dynamic-eval", Pattern.compile("\\b(?:eval|exec|compile|breakpoint|getattr|setattr|globals|locals)\\s{0,16}\\(")),
            new Signature("file-access", Pattern.compile("\\bopen\\s{0,16}\\(")),
            new Signature("dangerous-import", Pattern.compile("\\bimport\\s{1,16}(?:os|sys|subprocess|socket|ctypes|shutil)\\b")),
            new Signature("os-command", Pattern.compile("\\bos\\s{0,16}\\.\\s{0,16}(?:system|popen|exec\\w{0,8})\\b")),
            new Signature("path-traversal", Pattern.compile("\\.\\./|/etc/(?:passwd|shadow)")),
            new Signature("control-chars", Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]")));

    private static final class State {
        long windowStart;
        int count;
        long strikeWindowStart;
        int strikes;
        long bannedUntil;
        long lastSeen;
    }

    private final PythonProperties.Security cfg;
    private final Clock clock;
    private final ConcurrentHashMap<String, State> clients = new ConcurrentHashMap<>();
    private final Deque<Event> events = new ArrayDeque<>();

    public SecurityGuard(PythonProperties.Security cfg) { this(cfg, Clock.systemUTC()); }

    SecurityGuard(PythonProperties.Security cfg, Clock clock) {
        this.cfg = cfg;
        this.clock = clock;
    }

    /** Checks the ban list and the per-minute request budget; counts the request when allowed. */
    public Verdict admit(String client) {
        if (!cfg.isEnabled()) return Verdict.ALLOW;
        long now = clock.millis();
        if (clients.size() >= cfg.getMaxTrackedClients() && !clients.containsKey(client)) {
            prune(now);
            if (clients.size() >= cfg.getMaxTrackedClients()) {
                record(client, "TABLE_FULL", "tracking table full, failing closed");
                return Verdict.RATE_LIMITED;
            }
        }
        Verdict[] out = {Verdict.ALLOW};
        clients.compute(client, (k, s) -> {
            State st = s == null ? new State() : s;
            st.lastSeen = now;
            if (st.bannedUntil > now) { out[0] = Verdict.BANNED; return st; }
            if (now - st.windowStart >= 60_000L) { st.windowStart = now; st.count = 0; }
            if (cfg.getMaxRequestsPerMinute() > 0 && st.count >= cfg.getMaxRequestsPerMinute()) out[0] = Verdict.RATE_LIMITED;
            else st.count++;
            return st;
        });
        if (out[0] != Verdict.ALLOW) record(client, out[0].name(), "request refused");
        return out[0];
    }

    /** Registers a hostile or failed attempt; bans the client once it has too many in the strike window. */
    public void strike(String client, String type, String detail) {
        record(client, type, detail);
        if (!cfg.isEnabled()) return;
        long now = clock.millis();
        boolean[] banned = {false};
        clients.compute(client, (k, s) -> {
            State st = s == null ? new State() : s;
            st.lastSeen = now;
            if (now - st.strikeWindowStart >= cfg.getStrikeWindowSeconds() * 1000L) { st.strikeWindowStart = now; st.strikes = 0; }
            if (++st.strikes >= cfg.getMaxStrikes()) {
                st.bannedUntil = now + cfg.getBanSeconds() * 1000L;
                st.strikes = 0;
                banned[0] = true;
            }
            return st;
        });
        if (banned[0]) record(client, "BANNED", "banned for " + cfg.getBanSeconds() + "s after repeated " + type);
    }

    /** Records an IDS event raised elsewhere (for example by the firewall) without striking the client. */
    public void event(String client, String type, String detail) { record(client, type, detail); }

    /** Vaccine: returns the name of the first matching signature, or null when the source looks clean. */
    public String scan(String source) {
        if (!cfg.isEnabled() || !cfg.isVaccine()) return null;
        for (Signature s : BUILTIN) if (s.pattern().matcher(source).find()) return s.name();
        String lower = source.toLowerCase(Locale.ROOT);
        for (String lit : cfg.getExtraSignatures()) {
            if (!lit.isEmpty() && lower.contains(lit.toLowerCase(Locale.ROOT))) return "custom";
        }
        return null;
    }

    public List<Event> recentEvents() {
        synchronized (events) { return new ArrayList<>(events); }
    }

    private void prune(long now) {
        long idle = Math.max(60_000L, Math.max(cfg.getStrikeWindowSeconds(), cfg.getBanSeconds()) * 1000L);
        clients.entrySet().removeIf(e -> e.getValue().bannedUntil <= now && now - e.getValue().lastSeen > idle);
    }

    private void record(String client, String type, String detail) {
        String safe = sanitize(client);
        Event ev = new Event(clock.instant(), safe, type, sanitize(detail));
        synchronized (events) {
            if (events.size() >= MAX_EVENTS) events.removeFirst();
            events.addLast(ev);
        }
        LOG.log(System.Logger.Level.WARNING, "security event type={0} client={1} detail={2}", type, safe, ev.detail());
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        String t = s.length() > 80 ? s.substring(0, 80) : s;
        return t.replaceAll("[^\\p{Print}]", "?");
    }
}
