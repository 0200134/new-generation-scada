package com.snoak.py;

/** A Python-level error (also used for syntax and sandbox-limit errors). */
public class PyException extends RuntimeException {
    private final String kind;
    private final String detail;
    private final int line;
    private final boolean infrastructure;

    public PyException(String kind, String message, int line) { this(kind, message, line, false); }

    public PyException(String kind, String message) { this(kind, message, 0, false); }

    private PyException(String kind, String message, int line, boolean infrastructure) {
        super(kind + ": " + message + (line > 0 ? " (line " + line + ")" : ""));
        this.kind = kind;
        this.detail = message;
        this.line = line;
        this.infrastructure = infrastructure;
    }

    /** Unexpected host-side failure: the cause is kept for logging but its text never reaches script output or HTTP responses. */
    public static PyException internal(Throwable cause) { return host("InternalError", "internal error", cause); }

    /**
     * A failure on the host side (a host function threw, the output sink failed), as opposed to an error the script
     * raised. Only these count as infrastructure failures: a script can {@code raise IOError(...)} itself, and that must
     * not open the circuit breaker for every other caller. {@code message} must not contain host exception text.
     */
    public static PyException host(String kind, String message, Throwable cause) {
        PyException e = new PyException(kind, message, 0, true);
        if (cause != null) e.initCause(cause);
        return e;
    }

    /**
     * This error as thrown by host code (a registered host function): the same kind and message, marked as an
     * infrastructure failure. Used at the host-call boundary, where nothing the script raised can arrive.
     */
    public PyException asHostFailure() {
        if (infrastructure) return this;
        PyException e = new PyException(kind, detail, line, true);
        e.initCause(this);
        return e;
    }

    /** The same error located at {@code line}; keeps whether it is an infrastructure failure, and its cause. */
    public PyException atLine(int line) {
        PyException e = new PyException(kind, detail, line, infrastructure);
        e.initCause(getCause());
        e.setStackTrace(getStackTrace());
        return e;
    }

    public String kind() { return kind; }

    public int line() { return line; }

    /** True only for host-side failures ({@link #host}, {@link #internal}, {@link #asHostFailure}); never for script-raised errors. */
    public boolean isInfrastructure() { return infrastructure; }
}
