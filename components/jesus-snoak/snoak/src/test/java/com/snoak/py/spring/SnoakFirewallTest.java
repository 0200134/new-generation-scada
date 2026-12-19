package com.snoak.py.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SnoakFirewallTest {
    private final PythonProperties props = new PythonProperties();
    private final PythonProperties.Firewall cfg = props.getFirewall();
    private final SecurityGuard guard = new SecurityGuard(props.getSecurity());

    private static MockHttpServletRequest post(String peer) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/python/run");
        r.setRemoteAddr(peer);
        r.setContentType("application/json");
        r.setContent("{\"source\":\"print(1)\"}".getBytes());
        return r;
    }

    /** Runs the request through a fresh firewall; returns the response (status 200 means it was passed on). */
    private MockHttpServletResponse send(MockHttpServletRequest req) throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        new SnoakFirewall(props, guard).doFilter(req, res, new MockFilterChain());
        return res;
    }

    private static final FilterChain MUST_NOT_RUN = (q, s) -> { throw new AssertionError("body reached the controller"); };

    private boolean lastEvent(String type) {
        var ev = guard.recentEvents();
        return !ev.isEmpty() && ev.get(ev.size() - 1).type().equals(type);
    }

    @Test
    void ordinaryJsonPostPassesAndCarriesNoFirewallEvent() throws Exception {
        assertEquals(200, send(post("203.0.113.5")).getStatus());
        assertTrue(guard.recentEvents().isEmpty());
    }

    @Test
    void denyListWinsOverAllowListAndDropsAreLoggedWithHeaders() throws Exception {
        cfg.setAllowCidrs(List.of("10.0.0.0/8"));
        cfg.setDenyCidrs(List.of("10.6.6.6"));
        assertEquals(200, send(post("10.1.2.3")).getStatus());
        MockHttpServletResponse denied = send(post("10.6.6.6"));
        assertEquals(403, denied.getStatus());
        assertEquals("nosniff", denied.getHeader("X-Content-Type-Options"));
        assertTrue(denied.getContentAsString().contains("\"error\":\"forbidden\""));
        assertTrue(lastEvent("FIREWALL_DENY"));
        assertEquals(403, send(post("192.0.2.1")).getStatus(), "outside the allow list");
    }

    @Test
    void ipv6AndIpv4MappedAddressesMatchTheSameRules() throws Exception {
        cfg.setDenyCidrs(List.of("192.0.2.0/24", "2001:db8::/32"));
        assertEquals(403, send(post("::ffff:192.0.2.9")).getStatus());
        assertEquals(403, send(post("2001:db8:0:0:0:0:0:1")).getStatus());
        assertEquals(200, send(post("2001:db9::1")).getStatus());
    }

    @Test
    void onlyJsonPostsFromNoForeignOriginGetThrough() throws Exception {
        MockHttpServletRequest get = post("203.0.113.5");
        get.setMethod("GET");
        MockHttpServletResponse r = send(get);
        assertEquals(405, r.getStatus());
        assertEquals("POST", r.getHeader("Allow"));

        MockHttpServletRequest form = post("203.0.113.5");
        form.setContentType("text/plain");
        assertEquals(415, send(form).getStatus(), "a cross-site form post is a simple request without preflight");

        MockHttpServletRequest withCharset = post("203.0.113.5");
        withCharset.setContentType("Application/JSON; charset=utf-8");
        assertEquals(200, send(withCharset).getStatus());

        MockHttpServletRequest browser = post("203.0.113.5");
        browser.addHeader("Origin", "https://evil.example");
        assertEquals(403, send(browser).getStatus());
        cfg.setAllowedOrigins(List.of("https://app.example/"));
        MockHttpServletRequest allowed = post("203.0.113.5");
        allowed.addHeader("Origin", "https://APP.example");
        assertEquals(200, send(allowed).getStatus());
    }

    @Test
    void conflictingLengthHeadersAreRefused() throws Exception {
        MockHttpServletRequest r = post("203.0.113.5");
        r.addHeader("Transfer-Encoding", "chunked");
        r.addHeader("Content-Length", "10");
        assertEquals(400, send(r).getStatus());
        assertTrue(lastEvent("FIREWALL_SMUGGLING"));
    }

    @Test
    void bannedClientsAreDroppedBeforeTheBodyIsRead() throws Exception {
        props.getSecurity().setMaxStrikes(1);
        guard.strike("198.51.100.7", "AUTH_FAILURE", "test");
        MockHttpServletResponse res = new MockHttpServletResponse();
        new SnoakFirewall(props, guard).doFilter(post("198.51.100.7"), res, MUST_NOT_RUN);
        assertEquals(403, res.getStatus());
    }

    @Test
    void forwardedForIsBelievedOnlyFromTrustedProxies() throws Exception {
        cfg.setTrustedProxies(List.of("10.0.0.0/8"));
        AtomicReference<String> seen = new AtomicReference<>();
        FilterChain capture = (q, s) -> seen.set(SnoakFirewall.clientOf((jakarta.servlet.http.HttpServletRequest) q));

        MockHttpServletRequest viaProxy = post("10.0.0.2");
        viaProxy.addHeader("X-Forwarded-For", "6.6.6.6, 198.51.100.7, 10.0.0.9");
        new SnoakFirewall(props, guard).doFilter(viaProxy, new MockHttpServletResponse(), capture);
        assertEquals("198.51.100.7", seen.get(), "rightmost untrusted hop; spoofed leftmost entries are ignored");

        MockHttpServletRequest direct = post("203.0.113.5");
        direct.addHeader("X-Forwarded-For", "1.2.3.4");
        new SnoakFirewall(props, guard).doFilter(direct, new MockHttpServletResponse(), capture);
        assertEquals("203.0.113.5", seen.get(), "an untrusted peer cannot choose its identity");

        MockHttpServletRequest garbage = post("10.0.0.2");
        garbage.addHeader("X-Forwarded-For", "evil.example.com");
        new SnoakFirewall(props, guard).doFilter(garbage, new MockHttpServletResponse(), capture);
        assertEquals("10.0.0.2", seen.get(), "a hostname is never resolved and never trusted");
    }

    @Test
    void forwardedClientIsWhatTheDenyListSees() throws Exception {
        cfg.setTrustedProxies(List.of("10.0.0.2"));
        cfg.setDenyCidrs(List.of("198.51.100.0/24"));
        MockHttpServletRequest r = post("10.0.0.2");
        r.addHeader("X-Forwarded-For", "198.51.100.7");
        assertEquals(403, send(r).getStatus());
    }

    @Test
    void oneClientCannotHoldMoreThanItsShareOfInFlightRequests() throws Exception {
        cfg.setMaxConcurrentPerClient(1);
        SnoakFirewall fw = new SnoakFirewall(props, guard);
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try {
                fw.doFilter(post("203.0.113.5"), new MockHttpServletResponse(), (q, s) -> {
                    inside.countDown();
                    try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        t.start();
        assertTrue(inside.await(5, TimeUnit.SECONDS));
        MockHttpServletResponse second = new MockHttpServletResponse();
        fw.doFilter(post("203.0.113.5"), second, new MockFilterChain());
        assertEquals(429, second.getStatus());
        assertNotNull(second.getHeader("Retry-After"));
        MockHttpServletResponse other = new MockHttpServletResponse();
        fw.doFilter(post("203.0.113.6"), other, new MockFilterChain());
        assertEquals(200, other.getStatus(), "other clients are unaffected");
        release.countDown();
        t.join(5000);
        assertEquals(0, fw.inFlightClients(), "idle clients leave no state behind");
        MockHttpServletResponse third = new MockHttpServletResponse();
        fw.doFilter(post("203.0.113.5"), third, new MockFilterChain());
        assertEquals(200, third.getStatus());
    }

    @Test
    void disabledFirewallPassesEverythingButStillAttributesTheClient() throws Exception {
        cfg.setEnabled(false);
        cfg.setDenyCidrs(List.of("0.0.0.0/0"));
        MockHttpServletRequest r = post("203.0.113.5");
        r.setContentType("text/plain");
        assertEquals(200, send(r).getStatus());
        assertEquals("203.0.113.5", r.getAttribute(SnoakFirewall.CLIENT_ATTRIBUTE));
    }

    @Test
    void malformedRulesFailAtStartupWithoutDnsLookups() {
        cfg.setDenyCidrs(List.of("cafe/8"));
        assertThrows(IllegalArgumentException.class, () -> new SnoakFirewall(props, guard));
        cfg.setDenyCidrs(List.of("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> new SnoakFirewall(props, guard));
    }

    @Test
    void paddingForwardedForCannotMoveAttributionOntoTheProxy() throws Exception {
        cfg.setTrustedProxies(List.of("10.0.0.2"));
        cfg.setDenyCidrs(List.of("198.51.100.0/24"));
        MockHttpServletRequest padded = post("10.0.0.2");
        padded.addHeader("X-Forwarded-For", "1.1.1.1, ".repeat(SnoakFirewall.MAX_FORWARDED_HOPS + 5) + "198.51.100.7");
        assertEquals(403, send(padded).getStatus(), "the client the proxy appended is still the one judged");
        assertEquals("198.51.100.7", padded.getAttribute(SnoakFirewall.CLIENT_ATTRIBUTE));
    }

    @Test
    void forwardedHopsWithPortsAreUnderstood() throws Exception {
        cfg.setTrustedProxies(List.of("10.0.0.0/8"));
        MockHttpServletRequest v4 = post("10.0.0.2");
        v4.addHeader("X-Forwarded-For", "198.51.100.7:4711");
        send(v4);
        assertEquals("198.51.100.7", v4.getAttribute(SnoakFirewall.CLIENT_ATTRIBUTE));
        MockHttpServletRequest v6 = post("10.0.0.2");
        v6.addHeader("X-Forwarded-For", "[2001:db8::7]:4711");
        send(v6);
        assertEquals("2001:db8:0:0:0:0:0:7", v6.getAttribute(SnoakFirewall.CLIENT_ATTRIBUTE));
    }

    @Test
    void rateLimitAndApiKeyAreEnforcedBeforeTheBodyIsRead() throws Exception {
        props.getSecurity().setMaxRequestsPerMinute(2);
        props.getSecurity().setMaxStrikes(10);
        props.getWeb().setApiKey("k");
        SnoakFirewall fw = new SnoakFirewall(props, guard);

        MockHttpServletResponse noKey = new MockHttpServletResponse();
        fw.doFilter(post("203.0.113.5"), noKey, MUST_NOT_RUN);
        assertEquals(401, noKey.getStatus());
        assertEquals("nosniff", noKey.getHeader("X-Content-Type-Options"));
        assertTrue(lastEvent("AUTH_FAILURE"));

        MockHttpServletRequest withKey = post("203.0.113.5");
        withKey.addHeader("X-Snoak-Key", "k");
        MockHttpServletResponse ok = new MockHttpServletResponse();
        fw.doFilter(withKey, ok, new MockFilterChain());
        assertEquals(200, ok.getStatus());
        assertEquals(Boolean.TRUE, withKey.getAttribute(SnoakFirewall.GATED_ATTRIBUTE));

        MockHttpServletRequest third = post("203.0.113.5");
        third.addHeader("X-Snoak-Key", "k");
        MockHttpServletResponse limited = new MockHttpServletResponse();
        fw.doFilter(third, limited, MUST_NOT_RUN);
        assertEquals(429, limited.getStatus(), "the budget is spent before any body is parsed");
        assertEquals("60", limited.getHeader("Retry-After"));
    }

    @Test
    void junkRequestsSpendTheRateBudgetToo() throws Exception {
        props.getSecurity().setMaxRequestsPerMinute(1);
        SnoakFirewall fw = new SnoakFirewall(props, guard);
        MockHttpServletRequest form = post("203.0.113.5");
        form.setContentType("text/plain");
        MockHttpServletResponse r1 = new MockHttpServletResponse();
        fw.doFilter(form, r1, MUST_NOT_RUN);
        assertEquals(415, r1.getStatus());
        MockHttpServletResponse r2 = new MockHttpServletResponse();
        fw.doFilter(post("203.0.113.5"), r2, MUST_NOT_RUN);
        assertEquals(429, r2.getStatus());
    }

    @Test
    void disabledFirewallStillAdmitsAndAuthenticates() throws Exception {
        cfg.setEnabled(false);
        props.getWeb().setApiKey("k");
        MockHttpServletResponse res = new MockHttpServletResponse();
        new SnoakFirewall(props, guard).doFilter(post("203.0.113.5"), res, MUST_NOT_RUN);
        assertEquals(401, res.getStatus());
    }
}
