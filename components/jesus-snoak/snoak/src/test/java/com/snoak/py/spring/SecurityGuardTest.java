package com.snoak.py.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class SecurityGuardTest {
    private static final class MutableClock extends Clock {
        long now = 1_000_000L;
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
    }

    private final MutableClock clock = new MutableClock();
    private final PythonProperties.Security cfg = new PythonProperties.Security();

    @Test
    void rateLimitResetsEachMinute() {
        cfg.setMaxRequestsPerMinute(3);
        var g = new SecurityGuard(cfg, clock);
        for (int i = 0; i < 3; i++) assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("1.1.1.1"));
        assertEquals(SecurityGuard.Verdict.RATE_LIMITED, g.admit("1.1.1.1"));
        assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("2.2.2.2"));
        clock.now += 60_000;
        assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("1.1.1.1"));
    }

    @Test
    void repeatedStrikesBanThenBanExpires() {
        cfg.setMaxStrikes(3);
        cfg.setBanSeconds(10);
        var g = new SecurityGuard(cfg, clock);
        for (int i = 0; i < 3; i++) g.strike("9.9.9.9", "AUTH_FAILURE", "x");
        assertEquals(SecurityGuard.Verdict.BANNED, g.admit("9.9.9.9"));
        assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("8.8.8.8"));
        clock.now += 10_001;
        assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("9.9.9.9"));
        assertTrue(g.recentEvents().stream().anyMatch(e -> e.type().equals("BANNED")));
    }

    @Test
    void failsClosedWhenTrackingTableIsFull() {
        cfg.setMaxTrackedClients(2);
        var g = new SecurityGuard(cfg, clock);
        g.admit("a");
        g.admit("b");
        assertEquals(SecurityGuard.Verdict.RATE_LIMITED, g.admit("c"));
        assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("a"));
    }

    @Test
    void vaccineFlagsKnownBadPatternsButNotPlainScripts() {
        cfg.getExtraSignatures().add("Rm -Rf");
        var g = new SecurityGuard(cfg, clock);
        assertNull(g.scan("print(sum(range(10)))\nopened = 1\nx = 'a/b'"));
        assertEquals("dynamic-import", g.scan("__import__('os')"));
        assertEquals("dynamic-eval", g.scan("eval ('1')"));
        assertEquals("file-access", g.scan("f = open('x')"));
        assertEquals("dangerous-import", g.scan("import  os"));
        assertEquals("path-traversal", g.scan("'../../etc/passwd'"));
        assertEquals("control-chars", g.scan("print(1)\u0000"));
        assertEquals("custom", g.scan("# rm -rf /"));
        cfg.setVaccine(false);
        assertNull(g.scan("__import__('os')"));
    }

    @Test
    void eventLogIsBoundedAndSanitised() {
        var g = new SecurityGuard(cfg, clock);
        for (int i = 0; i < 600; i++) g.strike("c", "VACCINE", "bad\nline\u0007" + "x".repeat(200));
        assertTrue(g.recentEvents().size() <= 500);
        var e = g.recentEvents().get(0);
        assertNotNull(e);
        assertTrue(e.detail().length() <= 80 && !e.detail().contains("\n"));
    }

    @Test
    void disabledGuardAllowsEverything() {
        cfg.setEnabled(false);
        cfg.setMaxRequestsPerMinute(1);
        var g = new SecurityGuard(cfg, clock);
        for (int i = 0; i < 5; i++) assertEquals(SecurityGuard.Verdict.ALLOW, g.admit("x"));
        assertNull(g.scan("__import__('os')"));
    }
}
