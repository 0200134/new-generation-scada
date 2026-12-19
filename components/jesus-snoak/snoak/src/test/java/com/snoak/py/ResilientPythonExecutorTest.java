package com.snoak.py;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ResilientPythonExecutorTest {
    private static ResilientPythonExecutor.Config cfg(int concurrent, int retries) {
        return new ResilientPythonExecutor.Config(concurrent, Duration.ZERO, retries, Duration.ofMillis(1), 50f, 5, Duration.ofMinutes(1));
    }

    @Test
    void bulkheadRejectsWhenSaturated() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        PythonEngine engine = new PythonEngine().register("block", a -> {
            entered.countDown();
            try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return null;
        });
        var exec = new ResilientPythonExecutor(engine, cfg(1, 0));
        Thread t = new Thread(() -> exec.run("block()"));
        t.start();
        entered.await();
        assertThrows(BulkheadFullException.class, () -> exec.run("x = 1"));
        release.countDown();
        t.join();
        assertEquals(1L, exec.run("x = 1").globals().get("x"));
    }

    @Test
    void scriptErrorsDoNotOpenCircuitButHostFailuresDo() {
        PythonEngine engine = new PythonEngine().register("boom", a -> { throw new PyException("HostError", "down"); });
        var exec = new ResilientPythonExecutor(engine, cfg(4, 0));
        for (int i = 0; i < 10; i++) assertThrows(PyException.class, () -> exec.run("1 // 0"));
        assertEquals(CircuitBreaker.State.CLOSED, exec.circuitBreaker().getState());
        for (int i = 0; i < 5; i++) assertThrows(Exception.class, () -> exec.run("boom()"));
        assertThrows(CallNotPermittedException.class, () -> exec.run("x = 1"));
    }

    @Test
    void retriesInfrastructureFailuresOnly() {
        AtomicInteger calls = new AtomicInteger();
        PythonEngine engine = new PythonEngine().register("flaky", a -> {
            if (calls.incrementAndGet() < 3) throw new PyException("HostError", "transient");
            return 7L;
        });
        var exec = new ResilientPythonExecutor(engine, cfg(4, 2));
        assertEquals(7L, exec.run("r = flaky()").globals().get("r"));
        assertEquals(3, calls.get());
        calls.set(0);
        assertThrows(PyException.class, () -> exec.run("1 // 0"));
        assertEquals(0, calls.get());
    }
}
