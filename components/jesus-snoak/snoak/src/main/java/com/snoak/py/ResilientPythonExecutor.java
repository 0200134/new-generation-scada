package com.snoak.py;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * Wraps a {@link PythonEngine} with a bulkhead (concurrency cap), circuit breaker and retry.
 * Per-run timeouts are enforced by the engine's {@link Limits#maxMillis()}. Retries default to 0 because a
 * retry re-runs the whole script, repeating any side effects of host functions; enable only for idempotent hosts.
 *
 * <p>Only infrastructure failures ({@link #INFRA_ERRORS} raised by the host, see {@link PyException#isInfrastructure()},
 * e.g. a failing host function) count toward the circuit breaker and trigger retries; faults in the script itself
 * (syntax errors, limit hits, guest exceptions, including a script's own {@code raise IOError(...)}) are deterministic,
 * so they are returned to the caller untouched.
 */
public final class ResilientPythonExecutor {
    static final Set<String> INFRA_ERRORS = Set.of("InternalError", "IOError", "HostError");

    /** Tunables for {@link ResilientPythonExecutor}. */
    public record Config(int maxConcurrent, Duration maxWait, int retryAttempts, Duration retryBackoff,
                         float failureRateThreshold, int slidingWindow, Duration openDuration) {
        public static Config defaults() {
            return new Config(16, Duration.ofMillis(200), 0, Duration.ofMillis(100), 50f, 20, Duration.ofSeconds(30));
        }
    }

    private final PythonEngine engine;
    private final Bulkhead bulkhead;
    private final CircuitBreaker breaker;
    private final Retry retry;

    public ResilientPythonExecutor(PythonEngine engine, Config c) {
        this.engine = engine;
        this.bulkhead = Bulkhead.of("python", BulkheadConfig.custom()
                .maxConcurrentCalls(c.maxConcurrent()).maxWaitDuration(c.maxWait()).build());
        this.breaker = CircuitBreaker.of("python", CircuitBreakerConfig.custom()
                .failureRateThreshold(c.failureRateThreshold())
                .slidingWindowSize(c.slidingWindow())
                .minimumNumberOfCalls(Math.min(5, c.slidingWindow()))
                .waitDurationInOpenState(c.openDuration())
                .recordException(ResilientPythonExecutor::isInfra)
                .build());
        this.retry = Retry.of("python", RetryConfig.custom()
                .maxAttempts(c.retryAttempts() + 1)
                .waitDuration(c.retryBackoff())
                .retryOnException(ResilientPythonExecutor::isInfra)
                .build());
    }

    private static boolean isInfra(Throwable t) {
        return t instanceof PyException pe && pe.isInfrastructure() && INFRA_ERRORS.contains(pe.kind());
    }

    public PythonEngine.Result run(String source) { return run(source, Map.of()); }

    /**
     * @throws io.github.resilience4j.bulkhead.BulkheadFullException when too many scripts are running
     * @throws io.github.resilience4j.circuitbreaker.CallNotPermittedException while the circuit is open
     * @throws PyException for script or infrastructure errors
     */
    public PythonEngine.Result run(String source, Map<String, ?> variables) {
        return Bulkhead.decorateSupplier(bulkhead,
                Retry.decorateSupplier(retry,
                        CircuitBreaker.decorateSupplier(breaker, () -> engine.run(source, variables)))).get();
    }

    /** Reports script errors, saturation and an open circuit as a failed Outcome; fatal JVM errors propagate. */
    public PythonEngine.Outcome runSafe(String source, Map<String, ?> variables) {
        try {
            PythonEngine.Result r = run(source, variables);
            return new PythonEngine.Outcome(true, r.output(), r.globals(), null, null, 0);
        } catch (io.github.resilience4j.bulkhead.BulkheadFullException
                 | io.github.resilience4j.circuitbreaker.CallNotPermittedException e) {
            return new PythonEngine.Outcome(false, "", Map.of(), "Unavailable", "service busy or temporarily unavailable", 0);
        } catch (PyException e) {
            return new PythonEngine.Outcome(false, "", Map.of(), e.kind(), e.getMessage(), e.line());
        } catch (RuntimeException e) {
            return new PythonEngine.Outcome(false, "", Map.of(), "InternalError", "internal error", 0);
        }
    }

    public Bulkhead bulkhead() { return bulkhead; }

    public CircuitBreaker circuitBreaker() { return breaker; }

    public Retry retry() { return retry; }
}
