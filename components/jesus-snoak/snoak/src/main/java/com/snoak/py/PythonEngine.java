package com.snoak.py;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Embeddable entry point. Thread-safe: every {@link #run} call uses an isolated interpreter.
 * Scripts run on a dedicated large-stack thread so deep recursion maps to a Python RecursionError.
 * A timed-out execution interrupts that thread, but Java cannot forcibly stop a non-cooperative host callback;
 * registered callbacks must use bounded, interruptible operations.
 */
public final class PythonEngine {
    private static final long STACK_BYTES = 128L * 1024 * 1024;

    private final Limits limits;
    private final Map<String, Function<Object[], Object>> hostFunctions = new LinkedHashMap<>();

    public PythonEngine() { this(Limits.defaults()); }

    private NetPolicy net = NetPolicy.disabled();

    public PythonEngine(Limits limits) { this.limits = limits; }

    /** Enables the script-visible {@code net} object under the given policy (off by default). */
    public PythonEngine withNet(NetPolicy policy) {
        this.net = policy == null ? NetPolicy.disabled() : policy;
        return this;
    }

    /**
     * Exposes a host (Java) function to scripts, e.g. to call a Spring bean. Callbacks must use bounded,
     * interruptible operations because execution timeouts cannot forcibly stop a callback that ignores interruption.
     */
    public PythonEngine register(String name, Function<Object[], Object> fn) {
        hostFunctions.put(name, fn);
        return this;
    }

    /** Bounded model check of all contract-bearing top-level functions; see {@link Verifier}. Nothing else is executed. */
    public java.util.List<Verifier.Verification> verify(String source) { return verify(source, 5); }

    public java.util.List<Verifier.Verification> verify(String source, int bound) {
        long millis = limits.maxMillis() > 0 ? limits.maxMillis() : 5_000;
        // Same isolation as run(): large-stack worker thread so hostile input cannot overflow the caller's stack.
        AtomicReference<Object> outcome = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
            try { outcome.set(Verifier.verify(source, bound, limits.withMaxMillis(millis))); }
            catch (RuntimeException | Error e) { outcome.set(e); }
        }, "pyverify", STACK_BYTES);
        t.setDaemon(true);
        t.start();
        try {
            t.join(millis * 10 + 2_000);
        } catch (InterruptedException e) {
            t.interrupt();
            Thread.currentThread().interrupt();
            throw new PyException("LimitError", "execution interrupted");
        }
        if (t.isAlive()) {
            t.interrupt();
            throw new PyException("LimitError", "verification time limit exceeded");
        }
        Object r = outcome.get();
        if (r instanceof Error error) throw error;
        if (r instanceof PyException pe) throw pe;
        if (r instanceof RuntimeException failure) throw PyException.internal(failure);
        if (!(r instanceof java.util.List<?>)) {
            throw new IllegalStateException("verification worker returned no result");
        }
        @SuppressWarnings("unchecked") java.util.List<Verifier.Verification> l = (java.util.List<Verifier.Verification>) r;
        return l;
    }

    /** Verifies first and refuses to run when a contract is violated or a function fails within the bound. */
    public Result runVerified(String source, Map<String, ?> variables) {
        for (Verifier.Verification v : verify(source)) {
            if (v.status() == Verifier.Status.VIOLATED || v.status() == Verifier.Status.FAILS) {
                throw new PyException("VerificationError", v.function() + ": " + v.detail());
            }
        }
        return run(source, variables);
    }

    public Limits limits() { return limits; }

    /** Result of a script run: captured output plus final global variables (data only; functions and exceptions are left out). */
    public record Result(String output, Map<String, Object> globals) {}

    public Result run(String source) { return run(source, Map.of()); }

    /** Runs a script; {@code variables} (str, long, double, boolean, List, Map) are visible as globals. */
    public Result run(String source, Map<String, ?> variables) {
        return run(source, variables, new StringBuilder());
    }

    /** Outcome of {@link #runSafe}; partial output is kept for nonfatal script failures. */
    public record Outcome(boolean ok, String output, Map<String, Object> globals, String errorKind, String errorMessage, int line) {}

    /** Converts script, limit and unexpected runtime failures into an {@link Outcome}; fatal JVM errors propagate. */
    public Outcome runSafe(String source, Map<String, ?> variables) {
        StringBuilder out = new StringBuilder();
        try {
            Result r = run(source, variables == null ? Map.of() : variables, out);
            return new Outcome(true, r.output(), r.globals(), null, null, 0);
        } catch (PyException e) {
            return new Outcome(false, out.toString(), Map.of(), e.kind(), e.getMessage(), e.line());
        } catch (RuntimeException e) {
            return new Outcome(false, out.toString(), Map.of(), "InternalError", "internal error", 0);
        }
    }

    private Result run(String source, Map<String, ?> variables, StringBuilder out) {
        if (source == null) throw new PyException("TypeError", "script source must not be null");
        if (source.length() > limits.maxCollectionSize()) {
            throw new PyException("LimitError", "source exceeds collection size limit");
        }
        final Map<String, ?> hostVariables = variables == null ? Map.of() : variables;
        AtomicReference<Object> outcome = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
            Net.Namespace ns = null;
            try {
                Map<String, Object> host = new LinkedHashMap<>();
                long[] hostValueCount = {0};
                if (hostVariables.size() > limits.maxCollectionSize()) {
                    throw new PyException("LimitError", "too many host variables");
                }
                hostVariables.forEach((k, v) -> {
                    if (k == null) throw new PyException("TypeError", "variable names must not be null");
                    if (k.length() > limits.maxCollectionSize()) throw new PyException("LimitError", "host variable name too large");
                    host.put(k, normalize(v, 0, limits.maxCollectionSize(), new java.util.IdentityHashMap<>(),
                            hostValueCount));
                });
                hostFunctions.forEach((k, f) -> host.put(k, (Interpreter.Builtin) args -> callHost(k, f, args)));
                Interpreter in = new Interpreter(limits, out, host);
                if (net.enabled()) {
                    ns = new Net.Namespace(net, in::remainingMillis);
                    in.globals().put("net", ns);
                }
                in.run(new Parser(source).parseProgram());
                outcome.set(in.exportedGlobals());
            } catch (OutOfMemoryError e) {
                // Guest-driven allocation blow-up is a resource limit, not a host fault, so it must not trip the circuit breaker.
                outcome.set(new PyException("LimitError", "memory limit exceeded"));
            } catch (RuntimeException | Error e) {
                outcome.set(e);
            } finally {
                if (ns != null) ns.close();
            }
        }, "pyengine", STACK_BYTES);
        t.setDaemon(true);
        t.start();
        try {
            t.join(limits.maxMillis() > 0 ? limits.maxMillis() + 2_000 : 0);
        } catch (InterruptedException e) {
            t.interrupt();
            Thread.currentThread().interrupt();
            throw new PyException("LimitError", "execution interrupted");
        }
        if (t.isAlive()) {
            t.interrupt();
            throw new PyException("LimitError", "time limit exceeded");
        }
        Object r = outcome.get();
        if (r instanceof Error error) throw error;
        if (r instanceof PyException pe) throw pe;
        if (r instanceof RuntimeException failure) throw PyException.internal(failure);
        if (!(r instanceof Map<?, ?>)) throw new IllegalStateException("script worker returned no result");
        @SuppressWarnings("unchecked") Map<String, Object> g = (Map<String, Object>) r;
        return new Result(out.toString(), g);
    }

    /**
     * The host/script boundary. A host function signalling an infrastructure failure ({@code HostError},
     * {@code InternalError}, {@code IOError}) is marked as one, and any other exception from host code becomes an
     * InternalError; other script-level errors it throws (a TypeError for bad arguments) stay script errors. Scripts
     * cannot raise anything from in here, so they cannot fake an infrastructure failure.
     */
    private static Object callHost(String name, Function<Object[], Object> f, java.util.List<Object> args) {
        try {
            return f.apply(args.toArray());
        } catch (PyException e) {
            throw ResilientPythonExecutor.INFRA_ERRORS.contains(e.kind()) ? e.asHostFailure() : e;
        } catch (RuntimeException e) {
            throw PyException.internal(e);
        }
    }

    // Maps Java values (e.g. from JSON) onto the interpreter's value model.
    private static Object normalize(Object v, int depth, long limit,
                                     java.util.IdentityHashMap<Object, Boolean> seen, long[] count) {
        countHostValue(count, 1, limit);
        if (v instanceof String s) {
            countHostValue(count, s.length(), limit);
            return s;
        }
        if (v == null || v instanceof Boolean || v instanceof Long || v instanceof Double) return v;
        if (v instanceof Integer || v instanceof Short || v instanceof Byte) return ((Number) v).longValue();
        if (v instanceof Float || v instanceof java.math.BigDecimal) return ((Number) v).doubleValue();
        if (depth > 100) throw new PyException("LimitError", "host variable nesting too deep");
        if (v instanceof java.util.Collection<?> c) {
            if (seen.put(c, Boolean.TRUE) != null) throw new PyException("LimitError", "cyclic host variable");
            try {
                java.util.List<Object> l = new java.util.ArrayList<>();
                c.forEach(x -> l.add(normalize(x, depth + 1, limit, seen, count)));
                return l;
            } finally {
                seen.remove(c);
            }
        }
        if (v instanceof Map<?, ?> m) {
            if (seen.put(m, Boolean.TRUE) != null) throw new PyException("LimitError", "cyclic host variable");
            try {
                Map<Object, Object> r = new LinkedHashMap<>();
                m.forEach((k, x) -> r.put(normalize(k, depth + 1, limit, seen, count),
                        normalize(x, depth + 1, limit, seen, count)));
                return r;
            } finally {
                seen.remove(m);
            }
        }
        throw new PyException("TypeError", "unsupported variable type " + v.getClass().getSimpleName());
    }

    private static void countHostValue(long[] count, long amount, long limit) {
        if (amount > limit - count[0]) throw new PyException("LimitError", "host variable too large");
        count[0] += amount;
    }
}
