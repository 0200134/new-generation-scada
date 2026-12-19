package com.snoak.py;

import com.snoak.py.Ast.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** Tree-walking evaluator. Instances are single-use per execution; not thread-safe. */
final class Interpreter {
    /** Host- or built-in function. */
    interface Builtin { Object call(List<Object> args); }

    /** Host-provided object with script-callable methods (network blocks). */
    interface Native {
        String typeName();
        Object call(String method, List<Object> args);
    }

    static final class PyTuple extends ArrayList<Object> {
        private int hash;
        private boolean hashed;

        PyTuple(List<Object> src) { super(src); }

        /** Python equality (1 == 1.0 == True, tuple != list), charged per element; used by dict lookups on tuple keys. */
        @Override public boolean equals(Object o) { return o instanceof PyTuple t && Interpreter.equal(this, t); }

        /** Consistent with {@link #equals}; cached, as a tuple used as a key holds no mutable containers. */
        @Override public int hashCode() {
            if (!hashed) {
                int h = 1;
                for (Object o : this) { charge(); h = 31 * h + hashOf(o); }
                hash = h;
                hashed = true;
            }
            return hash;
        }
    }

    /** Hash consistent with {@link #equal}: equal numbers of any type hash alike. */
    static int hashOf(Object o) {
        if (o == null) return 0;
        if (o instanceof Boolean b) return Long.hashCode(b ? 1 : 0);
        if (o instanceof Long l) return Long.hashCode(l);
        if (o instanceof Double d) {
            if (d == Math.rint(d) && d >= -0x1p63 && d < 0x1p63) return Long.hashCode((long) (double) d);
            return d.isNaN() ? 0x7ff80000 : Double.hashCode(d);
        }
        return o.hashCode();
    }

    private static final ThreadLocal<Interpreter> CURRENT = new ThreadLocal<>();

    /**
     * Charges one step to the interpreter running on this thread. Structural work on guest values (comparison,
     * hashing, repr, copying) happens inside a single AST step and can be exponential for aliased values such as
     * {@code x = [x, x]}, so it must count against the step and time limits like everything else.
     */
    static void charge() {
        Interpreter in = CURRENT.get();
        if (in != null) in.tick();
    }

    /** Fails once a string being built passes the collection size limit. */
    static void checkBuilt(StringBuilder sb) {
        Interpreter in = CURRENT.get();
        if (in != null && sb.length() > in.limits.maxCollectionSize()) throw new PyException("LimitError", "string too large");
    }

    record PyRange(long start, long stop, long step) implements Iterable<Object> {
        /**
         * Exact length as an <em>unsigned</em> long: a range such as {@code range(-2**63 + 1, 2**63 - 1)} has more
         * than {@code Long.MAX_VALUE} elements, which signed arithmetic would overflow (and clamp to 0).
         */
        long unsignedSize() {
            if (step > 0 ? start >= stop : start <= stop) return 0;
            long span = step > 0 ? stop - start : start - stop; // exact as unsigned: the true span is below 2**64
            long st = step > 0 ? step : -step;                   // |Long.MIN_VALUE| is 2**63 as unsigned
            return Long.divideUnsigned(span - 1, st) + 1;
        }

        /** Length saturated at {@code Long.MAX_VALUE} (iteration that long is stopped by the step limit anyway). */
        long size() {
            long n = unsignedSize();
            return n < 0 ? Long.MAX_VALUE : n;
        }

        /** {@code self[k]}; exact for every range, including those longer than {@code Long.MAX_VALUE}. */
        long get(long k, int line) {
            long n = unsignedSize();
            boolean ok = k >= 0 ? Long.compareUnsigned(k, n) < 0 : Long.compareUnsigned(-k, n) <= 0;
            if (!ok) throw new PyException("IndexError", "range object index out of range", line);
            long idx = k >= 0 ? k : n + k; // wraps to the right unsigned index
            return start + step * idx;     // the true value lies within [start, stop), so wrapping arithmetic is exact
        }

        @Override public Iterator<Object> iterator() {
            return new Iterator<>() {
                long i = 0, n = size();
                public boolean hasNext() { return i < n; }
                public Object next() { if (i >= n) throw new NoSuchElementException(); return start + step * i++; }
            };
        }
    }

    private final java.util.ArrayDeque<PyException> active = new java.util.ArrayDeque<>();

    static final class PyError {
        final String kind, message;
        PyError(String kind, String message) { this.kind = kind; this.message = message; }
    }

    static final class Scope {
        final Map<String, Object> vars = new HashMap<>();
        final Scope parent;
        Scope(Scope parent) { this.parent = parent; }

        Object lookup(String n) {
            for (Scope s = this; s != null; s = s.parent) if (s.vars.containsKey(n)) return s.vars.get(n);
            throw new PyException("NameError", "name '" + n + "' is not defined");
        }
    }

    final class PyFunction implements Builtin {
        final String name;
        final List<String> params;
        final List<Object> defaults;
        final List<Stmt> body;
        final Expr exprBody;
        final Scope closure;
        final List<Contract> requires, ensures;

        PyFunction(String name, List<String> params, List<Object> defaults, List<Stmt> body, Expr exprBody, Scope closure) {
            this(name, params, defaults, body, exprBody, closure, List.of(), List.of());
        }

        PyFunction(String name, List<String> params, List<Object> defaults, List<Stmt> body, Expr exprBody, Scope closure,
                   List<Contract> requires, List<Contract> ensures) {
            this.name = name; this.params = params; this.defaults = defaults;
            this.body = body; this.exprBody = exprBody; this.closure = closure;
            this.requires = requires; this.ensures = ensures;
        }

        private Scope bind(List<Object> args) {
            if (args.size() > params.size()) throw new PyException("TypeError", name + "() takes " + params.size() + " arguments but " + args.size() + " were given");
            Scope s = new Scope(closure);
            for (int i = 0; i < params.size(); i++) {
                Object v;
                if (i < args.size()) v = args.get(i);
                else if (defaults.get(i) != NO_DEFAULT) v = defaults.get(i);
                else throw new PyException("TypeError", name + "() missing argument '" + params.get(i) + "'");
                s.vars.put(params.get(i), v);
            }
            return s;
        }

        /** Whether {@code args} satisfy this function's own {@code requires} clauses; the body is not run. */
        boolean admits(List<Object> args) {
            Scope s = bind(args);
            for (Contract c : requires) if (!truthy(eval(c.cond(), s))) return false;
            return true;
        }

        @Override public Object call(List<Object> args) {
            Scope s = bind(args);
            if (++depth > limits.maxCallDepth()) { depth--; throw new PyException("RecursionError", "maximum recursion depth exceeded"); }
            try {
                check(requires, s, "PreconditionError", "precondition failed", " in " + name + "()");
                if (!ensures.isEmpty()) for (String p : params) s.vars.put("old_" + p, snapshot(s.vars.get(p)));
                if (exprBody != null) return eval(exprBody, s);
                Object r = execBlock(body, s);
                Object result = r instanceof Return2 rr ? rr.value : null;
                if (!ensures.isEmpty()) {
                    s.vars.put("result", result);
                    check(ensures, s, "PostconditionError", "postcondition failed", " in " + name + "()");
                }
                return result;
            } finally { depth--; }
        }

        @Override public String toString() { return "<function " + name + ">"; }
    }

    private static final Object NO_DEFAULT = new Object();
    private enum Flow { BREAK, CONTINUE }
    private record Return2(Object value) {}

    private final Limits limits;
    private final Appendable out;
    private final Scope globals = new Scope(null);
    private final long deadline;
    private long steps;
    private int depth;
    private long outChars;

    private final Map<String, Object> builtinValues;

    Interpreter(Limits limits, Appendable out, Map<String, Object> hostGlobals) {
        this.limits = limits;
        this.out = out;
        this.deadline = limits.maxMillis() > 0 ? System.nanoTime() + limits.maxMillis() * 1_000_000L : Long.MAX_VALUE;
        CURRENT.set(this); // interpreters run on their own worker thread; the latest one on a thread is the active one
        Builtins.install(this, globals.vars);
        builtinValues = Map.copyOf(globals.vars);
        globals.vars.putAll(hostGlobals);
    }

    Map<String, Object> globals() { return globals.vars; }

    /** Deepest container nesting {@link #exportedGlobals()} hands back; JSON writers refuse far less than a script can build. */
    static final int MAX_EXPORT_DEPTH = 100;

    /**
     * Globals to hand back to the host: script and host data only. Top-level functions, exceptions, host objects and
     * untouched builtins (pi, inf...) are left out. Values are copied into plain data (None, bool, int, float, str,
     * list, tuple, dict): anything else nested inside a container (a function, an exception, a range...) becomes its
     * repr string, and a container that contains itself becomes {@code "[...]"}/{@code "{...}"}, so the result can
     * always be written as JSON.
     *
     * <p>A JSON writer expands every reference, so {@code [b] * 1000000} or {@code x = [x, x]} would be written out in
     * full. The export therefore counts what it would write, one per value plus the length of every string, and
     * refuses ({@code LimitError}) a result above {@link Limits#maxCollectionSize()}.
     */
    Map<String, Object> exportedGlobals() {
        Map<String, Object> g = new LinkedHashMap<>();
        Export x = new Export(limits.maxCollectionSize());
        globals.vars.forEach((k, v) -> {
            if (k.startsWith("_") || v instanceof Builtin || v instanceof Native || v instanceof PyError) return;
            if (v != null && builtinValues.get(k) == v) return;
            x.spend(k.length());
            g.put(k, x.value(v, 0));
        });
        return g;
    }

    private static final class Export {
        private final java.util.IdentityHashMap<Object, Boolean> path = new java.util.IdentityHashMap<>();
        private final long budget;
        private long spent;

        Export(long budget) { this.budget = budget; }

        void spend(long n) {
            spent += n;
            if (spent > budget) throw new PyException("LimitError", "result too large to return (more than " + budget + " values and characters)");
        }

        Object value(Object v, int depth) {
            spend(1);
            if (v instanceof String s) { spend(s.length()); return s; }
            if (v == null || v instanceof Boolean || v instanceof Long || v instanceof Double) return v;
            if (!(v instanceof List<?>) && !(v instanceof Map<?, ?>)) { String r = repr(v); spend(r.length()); return r; }
            if (path.containsKey(v)) return v instanceof Map ? "{...}" : "[...]";
            if (depth >= MAX_EXPORT_DEPTH) throw new PyException("LimitError", "result nested deeper than " + MAX_EXPORT_DEPTH + " levels");
            path.put(v, Boolean.TRUE);
            try {
                if (v instanceof Map<?, ?> m) {
                    Map<Object, Object> out = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        Object key = e.getKey();
                        // Tuple and other non-scalar keys are named by their repr, as a JSON object needs string-like keys.
                        if (!(key == null || key instanceof String || key instanceof Long || key instanceof Boolean || key instanceof Double)) key = repr(key);
                        if (key instanceof String ks) spend(ks.length());
                        out.put(key, value(e.getValue(), depth + 1));
                    }
                    return out;
                }
                List<Object> items = new ArrayList<>();
                for (Object o : (List<?>) v) items.add(value(o, depth + 1));
                return v instanceof PyTuple ? new PyTuple(items) : items;
            } finally {
                path.remove(v);
            }
        }
    }

    void run(List<Stmt> program) {
        try {
            execBlock(program, globals);
        } catch (StackOverflowError e) {
            throw new PyException("RecursionError", "maximum recursion depth exceeded");
        } catch (PyException e) {
            throw e;
        } catch (ArithmeticException e) {
            throw new PyException("OverflowError", "integer overflow");
        } catch (RuntimeException e) {
            throw PyException.internal(e);
        }
    }

    void print(String s) {
        outChars += s.length();
        if (outChars > limits.maxOutputChars()) throw new PyException("LimitError", "output limit exceeded");
        try { out.append(s); } catch (java.io.IOException e) { throw PyException.host("IOError", "output could not be written", e); }
    }

    private void tick() {
        if (++steps > limits.maxSteps()) throw new PyException("LimitError", "step limit exceeded");
        if ((steps & 1023) == 0 && System.nanoTime() > deadline) throw new PyException("LimitError", "time limit exceeded");
        if (Thread.currentThread().isInterrupted()) throw new PyException("LimitError", "execution interrupted");
    }

    // ---- statements -------------------------------------------------

    private Object execBlock(List<Stmt> body, Scope s) {
        for (Stmt st : body) {
            Object r = exec(st, s);
            if (r != null) return r;
        }
        return null;
    }

    private Object exec(Stmt st, Scope s) {
        tick();
        switch (st) {
            case ExprStmt e -> eval(e.e(), s);
            case Assign a -> assign(a.target(), eval(a.value(), s), s);
            case AugAssign a -> {
                if (a.target() instanceof Index ix) {
                    // Container and key are evaluated once, as in Python: `d[f()] += 1` calls f() one time.
                    Object c = eval(ix.target(), s), k = eval(ix.index(), s);
                    Object v = augmented(a.op(), index(c, k, ix.line()), eval(a.value(), s), a.line());
                    store(c, k, v, ix.line());
                } else {
                    Object cur = eval(a.target(), s);
                    assign(a.target(), augmented(a.op(), cur, eval(a.value(), s), a.line()), s);
                }
            }
            case If i -> { return execBlock(truthy(eval(i.cond(), s)) ? i.then() : i.orElse(), s); }
            case While w -> {
                check(w.invariants(), s, "InvariantError", "loop invariant failed", " on entry");
                Long prev = null;
                while (truthy(eval(w.cond(), s))) {
                    tick();
                    if (w.decreases() != null) prev = variant(w.decreases(), s, prev);
                    Object r = execBlock(w.body(), s);
                    if (r instanceof Return2) return r;
                    check(w.invariants(), s, "InvariantError", "loop invariant failed", " after iteration");
                    if (r == Flow.BREAK) break;
                }
            }
            case For f -> {
                check(f.invariants(), s, "InvariantError", "loop invariant failed", " on entry");
                for (Object item : iterate(eval(f.iter(), s))) { // iterate() charges a step per element
                    assign(f.target(), item, s);
                    Object r = execBlock(f.body(), s);
                    if (r instanceof Return2) return r;
                    check(f.invariants(), s, "InvariantError", "loop invariant failed", " after iteration");
                    if (r == Flow.BREAK) break;
                }
            }
            case ContractStmt c -> throw new PyException("InternalError", "unextracted contract clause");
            case Def d -> {
                List<Object> defs = new ArrayList<>();
                for (Expr e : d.defaults()) defs.add(e == null ? NO_DEFAULT : eval(e, s));
                s.vars.put(d.name(), new PyFunction(d.name(), d.params(), defs, d.body(), null, s, d.requires(), d.ensures()));
            }
            case Return r -> { return new Return2(r.value() == null ? null : eval(r.value(), s)); }
            case Break b -> { return Flow.BREAK; }
            case Continue c -> { return Flow.CONTINUE; }
            case Pass p -> { }
            case Raise r -> throw raise(r, s);
            case Try t -> { return tryStmt(t, s); }
            case Assert a -> {
                if (!truthy(eval(a.cond(), s))) {
                    throw new PyException("AssertionError", a.msg() == null ? "" : str(eval(a.msg(), s)), a.line());
                }
            }
        }
        return null;
    }

    private void check(List<Contract> cs, Scope s, String kind, String what, String where) {
        for (Contract c : cs) {
            if (!truthy(eval(c.cond(), s))) throw new PyException(kind, what + ": " + c.text() + where, c.line());
        }
    }

    // A loop variant must be a non-negative int that strictly decreases every iteration.
    private Long variant(Contract c, Scope s, Long prev) {
        Object v = eval(c.cond(), s);
        if (!(v instanceof Long n) || n < 0) {
            throw new PyException("VariantError", "loop variant must be a non-negative int: " + c.text(), c.line());
        }
        if (prev != null && n >= prev) {
            throw new PyException("VariantError", "loop variant did not decrease: " + c.text() + " (" + prev + " -> " + n + ")", c.line());
        }
        return n;
    }

    private Object snapshot(Object v) { return snapshot(v, new java.util.IdentityHashMap<>()); }

    /** Deep copy for {@code old_} values; each container is copied once, so aliases and cycles are preserved, not re-walked. */
    private Object snapshot(Object v, java.util.IdentityHashMap<Object, Object> copies) {
        if (v instanceof PyTuple || !(v instanceof List<?> || v instanceof Map<?, ?>)) return v;
        Object done = copies.get(v);
        if (done != null) return done;
        tick();
        if (v instanceof List<?> l) {
            List<Object> r = new ArrayList<>();
            copies.put(v, r);
            for (Object o : l) r.add(snapshot(o, copies));
            return r;
        }
        Map<Object, Object> r = new LinkedHashMap<>();
        copies.put(v, r);
        for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) r.put(e.getKey(), snapshot(e.getValue(), copies));
        return r;
    }

    /** The name of a built-in exception constructor, or null when {@code v} is not one. */
    private String exceptionName(Object v) {
        for (String k : PARENTS.keySet()) if (builtinValues.get(k) == v) return k;
        return builtinValues.get("Exception") == v ? "Exception" : null;
    }

    private PyException raise(Raise r, Scope s) {
        if (r.value() == null) {
            if (active.isEmpty()) return new PyException("RuntimeError", "no active exception to re-raise", r.line());
            return active.peek();
        }
        Object v = eval(r.value(), s);
        // `raise ValueError` means `raise ValueError()`.
        if (v instanceof Builtin b && v == builtinValues.get(exceptionName(v))) v = b.call(new ArrayList<>());
        if (v instanceof PyError pe) return new PyException(pe.kind, pe.message, r.line());
        throw new PyException("TypeError", "exceptions must derive from BaseException", r.line());
    }

    private Object tryStmt(Try t, Scope s) {
        boolean fatal = false;
        try {
            PyException caught = null;
            Object result = null;
            try {
                result = execBlock(t.body(), s);
            } catch (PyException | ArithmeticException | StackOverflowError ex) {
                caught = convert(ex);
            } catch (RuntimeException ex) {
                caught = PyException.internal(ex);
            }
            if (caught == null) {
                return result != null || t.orelse() == null ? result : execBlock(t.orelse(), s);
            }
            for (Handler h : t.handlers()) {
                if (!catchable(caught, h.types())) continue;
                if (h.var() != null) s.vars.put(h.var(), new PyError(caught.kind(), caught.getMessage().replaceFirst("^[A-Za-z]+: ", "").replaceFirst(" \\(line \\d+\\)$", "")));
                active.push(caught);
                try {
                    return execBlock(h.body(), s);
                } finally {
                    active.pop();
                }
            }
            throw caught;
        } catch (PyException e) {
            fatal = e.kind().equals("LimitError");
            throw e;
        } catch (OutOfMemoryError e) {
            fatal = true;
            throw e;
        } finally {
            // A sandbox limit ends the run: no guest code runs after it, so a `return` in finally cannot swallow it.
            if (t.fin() != null && !fatal) {
                Object r = execBlock(t.fin(), s);
                if (r instanceof Return2) return r;
            }
        }
    }

    private static PyException convert(Throwable ex) {
        if (ex instanceof PyException pe) return pe;
        if (ex instanceof ArithmeticException) return new PyException("OverflowError", "integer overflow");
        return new PyException("RecursionError", "maximum recursion depth exceeded");
    }

    // Exception class hierarchy: kind -> parent kind.
    static final Map<String, String> PARENTS = Map.ofEntries(
            Map.entry("ZeroDivisionError", "ArithmeticError"), Map.entry("OverflowError", "ArithmeticError"),
            Map.entry("KeyError", "LookupError"), Map.entry("IndexError", "LookupError"),
            Map.entry("ArithmeticError", "Exception"), Map.entry("LookupError", "Exception"),
            Map.entry("ValueError", "Exception"), Map.entry("TypeError", "Exception"),
            Map.entry("RuntimeError", "Exception"), Map.entry("RecursionError", "RuntimeError"),
            Map.entry("PermissionError", "Exception"), Map.entry("AssertionError", "Exception"),
            Map.entry("NameError", "Exception"), Map.entry("AttributeError", "Exception"),
            Map.entry("IOError", "Exception"), Map.entry("NetworkError", "Exception"), Map.entry("TimeoutError", "NetworkError"),
            Map.entry("ContractError", "AssertionError"), Map.entry("PreconditionError", "ContractError"),
            Map.entry("PostconditionError", "ContractError"), Map.entry("InvariantError", "ContractError"),
            Map.entry("VariantError", "ContractError"), Map.entry("InternalError", "Exception"));

    // Sandbox limit errors must never be swallowed by guest code.
    private static boolean catchable(PyException pe, List<String> types) {
        String k = pe.kind();
        if (k.equals("LimitError")) return false;
        if (types.isEmpty()) return true;
        for (String want : types) {
            if (want.equals("BaseException")) return true;
            for (String c = k; c != null; c = PARENTS.get(c)) if (c.equals(want)) return true;
        }
        return false;
    }

    /** Comprehensions run in their own scope so loop variables do not leak, as in Python 3. */
    private Object comprehension(Comp c, Scope outer) {
        Scope inner = new Scope(outer);
        List<Object> list = new ArrayList<>();
        Map<Object, Object> map = new LinkedHashMap<>();
        compLoop(c, 0, inner, list, map);
        return c.kind().equals("dict") ? map : list;
    }

    private void compLoop(Comp c, int i, Scope s, List<Object> list, Map<Object, Object> map) {
        if (i == c.clauses().size()) {
            if (c.kind().equals("dict")) map.put(hashable(eval(c.key(), s)), eval(c.elem(), s));
            else list.add(eval(c.elem(), s));
            if (list.size() + map.size() > limits.maxCollectionSize()) throw new PyException("LimitError", "collection too large", c.line());
            return;
        }
        Ast.CompClause cl = c.clauses().get(i);
        for (Object item : iterate(eval(cl.iter(), s))) { // iterate() charges a step per element
            assign(cl.target(), item, s);
            if (cl.cond() == null || truthy(eval(cl.cond(), s))) compLoop(c, i + 1, s, list, map);
        }
    }

    private void assign(Expr target, Object v, Scope s) {
        switch (target) {
            case Name n -> s.vars.put(n.id(), v);
            case Index ix -> store(eval(ix.target(), s), eval(ix.index(), s), v, ix.line());
            case Tuple tu -> {
                List<Object> vals = new ArrayList<>();
                for (Object o : iterate(v)) vals.add(o);
                if (vals.size() != tu.items().size()) throw new PyException("ValueError", "cannot unpack " + vals.size() + " values into " + tu.items().size() + " targets");
                for (int i = 0; i < vals.size(); i++) assign(tu.items().get(i), vals.get(i), s);
            }
            default -> throw new PyException("SyntaxError", "cannot assign to expression");
        }
    }

    private void store(Object c, Object k, Object v, int line) {
        if (c instanceof PyTuple) throw new PyException("TypeError", "tuple does not support item assignment", line);
        if (c instanceof List<?> l) {
            @SuppressWarnings("unchecked") List<Object> lst = (List<Object>) l;
            lst.set(listIndex(lst, k, line), v);
        } else if (c instanceof Map<?, ?> m) {
            @SuppressWarnings("unchecked") Map<Object, Object> mm = (Map<Object, Object>) m;
            mm.put(hashable(k), v);
        } else throw new PyException("TypeError", typeName(c) + " does not support item assignment", line);
    }

    /** {@code cur op= value}: a list {@code +=} extends the list in place (aliases see it), everything else rebinds. */
    private Object augmented(String op, Object cur, Object value, int line) {
        if (op.equals("+") && cur instanceof List<?> l && !(cur instanceof PyTuple)) {
            @SuppressWarnings("unchecked") List<Object> lst = (List<Object>) l;
            List<Object> add = new ArrayList<>();
            for (Object o : iterate(value)) add.add(o);
            checkSize((long) lst.size() + add.size(), line);
            lst.addAll(add);
            return lst;
        }
        return binary(op, cur, value, line);
    }

    // ---- expressions ------------------------------------------------

    Object eval(Expr e, Scope s) {
        tick();
        return switch (e) {
            case Const c -> c.value();
            case Name n -> {
                try { yield s.lookup(n.id()); }
                catch (PyException ex) { throw ex.atLine(n.line()); }
            }
            case Bin b -> binary(b.op(), eval(b.l(), s), eval(b.r(), s), b.line());
            case Un u -> unary(u, eval(u.e(), s));
            case Logic l -> {
                Object a = eval(l.l(), s);
                yield l.and() ? (truthy(a) ? eval(l.r(), s) : a) : (truthy(a) ? a : eval(l.r(), s));
            }
            case Compare c -> {
                Object left = eval(c.first(), s);
                boolean ok = true;
                for (int i = 0; i < c.ops().size() && ok; i++) {
                    Object right = eval(c.rest().get(i), s);
                    ok = compare(c.ops().get(i), left, right, c.line());
                    left = right;
                }
                yield ok;
            }
            case Call c -> call(c, s);
            case Index ix -> index(eval(ix.target(), s), eval(ix.index(), s), ix.line());
            case Slice sl -> new SliceSpec(sl.lo() == null ? null : eval(sl.lo(), s), sl.hi() == null ? null : eval(sl.hi(), s),
                    sl.step() == null ? null : eval(sl.step(), s));
            case Attr a -> throw new PyException("AttributeError", "attribute access requires a call: ." + a.name(), a.line());
            case ListLit l -> { List<Object> r = new ArrayList<>(); for (Expr x : l.items()) r.add(eval(x, s)); yield r; }
            case Tuple t -> { List<Object> r = new ArrayList<>(); for (Expr x : t.items()) r.add(eval(x, s)); yield new PyTuple(r); }
            case DictLit d -> {
                Map<Object, Object> m = new LinkedHashMap<>();
                for (int i = 0; i < d.keys().size(); i++) m.put(hashable(eval(d.keys().get(i), s)), eval(d.values().get(i), s));
                yield m;
            }
            case IfExp i -> truthy(eval(i.cond(), s)) ? eval(i.a(), s) : eval(i.b(), s);
            case Comp c -> comprehension(c, s);
            case Lambda l -> new PyFunction("<lambda>", l.params(), new ArrayList<>(java.util.Collections.nCopies(l.params().size(), NO_DEFAULT)), null, l.body(), s);
            case FString f -> {
                StringBuilder sb = new StringBuilder();
                for (Object part : f.parts()) {
                    sb.append(part instanceof Expr x ? str(eval(x, s)) : (String) part);
                    checkBuilt(sb);
                }
                yield sb.toString();
            }
        };
    }

    private Object call(Call c, Scope s) {
        List<Object> args = new ArrayList<>();
        try {
            if (c.fn() instanceof Attr a) {
                Object target = eval(a.target(), s);
                for (Expr x : c.args()) args.add(eval(x, s));
                return Methods.invoke(this, target, a.name(), args);
            }
            Object fn = eval(c.fn(), s);
            for (Expr x : c.args()) args.add(eval(x, s));
            if (!(fn instanceof Builtin b)) throw new PyException("TypeError", "'" + typeName(fn) + "' object is not callable");
            return b.call(args);
        } catch (PyException ex) {
            if (c.line() > 0 && ex.line() == 0) throw ex.atLine(c.line());
            throw ex;
        }
    }

    private Object unary(Un u, Object v) {
        if (v instanceof Boolean b && !u.op().equals("not")) v = b ? 1L : 0L; // bool is an int
        return switch (u.op()) {
            case "not" -> !truthy(v);
            case "-" -> v instanceof Long l ? (Object) negate(l, u.line()) : v instanceof Double d ? (Object) (-d) : bad(u.op(), v, u.line());
            default -> v instanceof Long || v instanceof Double ? v : bad(u.op(), v, u.line());
        };
    }

    private Object bad(String op, Object v, int line) {
        throw new PyException("TypeError", "bad operand type for unary " + op + ": '" + typeName(v) + "'", line);
    }

    private static long negate(long v, int line) {
        if (v == Long.MIN_VALUE) throw new PyException("OverflowError", "integer overflow", line);
        return -v;
    }

    Object binary(String op, Object a, Object b) { return binary(op, a, b, 0); }

    Object binary(String op, Object a, Object b, int line) {
        if (a instanceof Boolean x) a = x ? 1L : 0L;
        if (b instanceof Boolean x) b = x ? 1L : 0L;
        if (a instanceof Long x && b instanceof Long y) {
            try {
                switch (op) {
                    case "+": return Math.addExact(x, y);
                    case "-": return Math.subtractExact(x, y);
                    case "*": return Math.multiplyExact(x, y);
                    case "/": if (y == 0) throw zero(line); return (double) x / y;
                    case "//":
                        if (y == 0) throw zero(line);
                        if (x == Long.MIN_VALUE && y == -1) throw new PyException("OverflowError", "integer overflow", line);
                        return Math.floorDiv(x, y);
                    case "%": if (y == 0) throw zero(line); return Math.floorMod(x, y);
                    case "**":
                        if (x == 0 && y < 0) throw new PyException("ZeroDivisionError", "0 cannot be raised to a negative power", line);
                        return y >= 0 ? (Object) ipow(x, y) : (Object) StrictMath.pow(x, y);
                    default: break;
                }
            } catch (ArithmeticException e) {
                throw new PyException("OverflowError", "integer overflow", line);
            }
        }
        if (a instanceof Number x && b instanceof Number y) {
            double p = x.doubleValue(), q = y.doubleValue();
            switch (op) {
                case "+": return fixed(p, q, '+');
                case "-": return fixed(p, q, '-');
                case "*": return fixed(p, q, '*');
                case "/": if (q == 0) throw zero(line); return p / q;
                case "//": if (q == 0) throw zero(line); return Math.floor(p / q);
                case "%": if (q == 0) throw zero(line); return p - Math.floor(p / q) * q;
                case "**":
                    if (p == 0 && q < 0) throw new PyException("ZeroDivisionError", "0.0 cannot be raised to a negative power", line);
                    return StrictMath.pow(p, q);
                default: break;
            }
        }
        if (op.equals("+")) {
            if (a instanceof String x && b instanceof String y) return checkStr(x.concat(y), line);
            if (a instanceof PyTuple x && b instanceof PyTuple y) { checkSize((long) x.size() + y.size(), line); List<Object> r = new ArrayList<>(x); r.addAll(y); return new PyTuple(r); }
            if (a instanceof List<?> x && b instanceof List<?> y && !(a instanceof PyTuple) && !(b instanceof PyTuple)) {
                checkSize((long) x.size() + y.size(), line);
                List<Object> r = new ArrayList<>(x); r.addAll(y); return r;
            }
        }
        if (op.equals("*")) {
            if (b instanceof Long && (a instanceof String || a instanceof List)) { Object t = a; a = b; b = t; }
            if (a instanceof Long n && b instanceof String str) {
                checkRepeat(n, str.length(), "string", line);
                return n <= 0 || str.isEmpty() ? "" : str.repeat((int) (long) n);
            }
            if (a instanceof Long n && b instanceof List<?> l) {
                checkRepeat(n, l.size(), "list", line);
                List<Object> r = new ArrayList<>();
                for (long i = 0; i < n && !l.isEmpty(); i++) { tick(); r.addAll(l); }
                return b instanceof PyTuple ? new PyTuple(r) : r;
            }
        }
        if (op.equals("%") && a instanceof String fmt) return Methods.percentFormat(this, fmt, b);
        throw new PyException("TypeError", "unsupported operand type(s) for " + op + ": '" + typeName(a) + "' and '" + typeName(b) + "'", line);
    }

    private void checkSize(long n, int line) {
        if (n > limits.maxCollectionSize()) throw new PyException("LimitError", "list too large", line);
    }

    // An overflowing n * unit cannot be below the limit, so it is reported as too large.
    private void checkRepeat(long n, long unit, String what, int line) {
        long total;
        try { total = Math.multiplyExact(n, unit); } catch (ArithmeticException e) { total = Long.MAX_VALUE; }
        if (total > limits.maxCollectionSize()) throw new PyException("LimitError", what + " too large", line);
    }

    private String checkStr(String s, int line) {
        if (s.length() > limits.maxCollectionSize()) throw new PyException("LimitError", "string too large", line);
        return s;
    }

    private static PyException zero(int line) { return new PyException("ZeroDivisionError", "division by zero", line); }

    // Exponentiation by squaring: O(log exp) multiplications, so huge exponents cannot stall the interpreter.
    private long ipow(long base, long exp) {
        if (base == 0 || base == 1) return exp == 0 ? 1 : base;
        if (base == -1) return exp % 2 == 0 ? 1 : -1;
        long r = 1;
        while (exp > 0) {
            tick();
            if ((exp & 1) == 1) r = Math.multiplyExact(r, base);
            exp >>= 1;
            if (exp > 0) base = Math.multiplyExact(base, base);
        }
        return r;
    }

    private boolean compare(String op, Object a, Object b, int line) {
        switch (op) {
            case "==": return equal(a, b);
            case "!=": return !equal(a, b);
            case "is": return a == b || (a == null && b == null) || (a instanceof Boolean && a.equals(b));
            case "is not": return !compare("is", a, b, line);
            case "in": return contains(b, a, line);
            case "not in": return !contains(b, a, line);
            default: break;
        }
        if (isNaN(a) || isNaN(b)) { order(a, b, line); return false; } // every ordering with nan is False
        int c = order(a, b, line);
        return switch (op) { case "<" -> c < 0; case ">" -> c > 0; case "<=" -> c <= 0; default -> c >= 0; };
    }

    private static boolean isNaN(Object v) { return v instanceof Double d && d.isNaN(); }

    /**
     * Exact numeric order: ints and floats compare by value without rounding the int (so 2**53 + 1 > 2.0**53), -0.0
     * equals 0.0, and nan sorts after every number. This is a total preorder, which List.sort requires.
     */
    static int compareNumbers(Number x, Number y) {
        if (x instanceof Long a && y instanceof Long b) return Long.compare(a, b);
        if (x instanceof Long a) return -compareDoubleLong(y.doubleValue(), a);
        if (y instanceof Long b) return compareDoubleLong(x.doubleValue(), b);
        double p = x.doubleValue(), q = y.doubleValue();
        if (p < q) return -1;
        if (p > q) return 1;
        if (p == q) return 0;
        return Boolean.compare(Double.isNaN(p), Double.isNaN(q));
    }

    private static int compareDoubleLong(double d, long l) {
        if (Double.isNaN(d) || d >= 0x1p63) return 1;
        if (d < -0x1p63) return -1;
        long t = (long) d; // exact: |d| < 2**63, truncated toward zero
        if (t != l) return Long.compare(t, l);
        double frac = d - (double) t; // exact
        return frac > 0 ? 1 : frac < 0 ? -1 : 0;
    }

    int order(Object a, Object b, int line) {
        tick();
        if (a instanceof Boolean x) a = x ? 1L : 0L;
        if (b instanceof Boolean x) b = x ? 1L : 0L;
        if (a instanceof Number x && b instanceof Number y) return compareNumbers(x, y);
        if (a instanceof String x && b instanceof String y) return compareCodePoints(x, y);
        if (a instanceof List<?> x && b instanceof List<?> y) {
            for (int i = 0; i < Math.min(x.size(), y.size()); i++) {
                int c = order(x.get(i), y.get(i), line);
                if (c != 0) return c;
            }
            return Integer.compare(x.size(), y.size());
        }
        throw new PyException("TypeError", "'<' not supported between '" + typeName(a) + "' and '" + typeName(b) + "'", line);
    }

    /** Python {@code ==}: numbers by exact value, containers element by element (a tuple never equals a list). */
    static boolean equal(Object a, Object b) { return equal(a, b, false); }

    private static boolean equal(Object a, Object b, boolean element) {
        charge();
        // Containers compare elements by identity first, as Python does; a lone nan is still unequal to itself.
        if (a == b && (element || !isNaN(a))) return true;
        if (a instanceof Boolean x) a = x ? 1L : 0L;
        if (b instanceof Boolean x) b = x ? 1L : 0L;
        if (a instanceof Number x && b instanceof Number y) return !isNaN(x) && !isNaN(y) && compareNumbers(x, y) == 0;
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if ((a instanceof PyTuple) != (b instanceof PyTuple) || x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) if (!equal(x.get(i), y.get(i), true)) return false;
            return true;
        }
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            if (x.size() != y.size()) return false;
            for (Map.Entry<?, ?> e : x.entrySet()) {
                if (!y.containsKey(e.getKey()) || !equal(e.getValue(), y.get(e.getKey()), true)) return false;
            }
            return true;
        }
        return a == null ? b == null : a.equals(b);
    }

    private boolean contains(Object c, Object item, int line) {
        if (c instanceof String s && item instanceof String t) return s.contains(t);
        if (c instanceof Map<?, ?> m) return m.containsKey(hashable(item)); // same key normalisation as d[k] and get()
        if (c instanceof PyRange || c instanceof List<?>) {
            for (Object o : iterate(c)) if (equal(o, item)) return true;
            return false;
        }
        throw new PyException("TypeError", "argument of type '" + typeName(c) + "' is not iterable", line);
    }

    @SuppressWarnings("unchecked")
    Object index(Object c, Object k, int line) {
        if (k instanceof Builtin) throw new PyException("TypeError", "invalid index", line);
        if (k instanceof SliceSpec sp) return Methods.slice(c, sp, line);
        if (c instanceof List<?> l) return l.get(listIndex((List<Object>) l, k, line));
        if (c instanceof String s) {
            // Indexes count code points, like len() and iteration (an emoji is one character, not two halves).
            codePoints(s);
            int i = (int) checkedIndex(cpCount, k, line);
            return s.substring(cpOffset(i), cpOffset(i + 1));
        }
        if (c instanceof Map<?, ?> m) {
            Object key = hashable(k);
            if (!m.containsKey(key)) throw new PyException("KeyError", repr(k), line);
            return m.get(key);
        }
        if (c instanceof PyRange r) {
            if (k instanceof Boolean b) k = b ? 1L : 0L;
            if (!(k instanceof Long i)) throw new PyException("TypeError", "range indices must be integers", line);
            return r.get(i, line);
        }
        throw new PyException("TypeError", "'" + typeName(c) + "' object is not subscriptable", line);
    }

    record SliceSpec(Object lo, Object hi, Object step) {}

    // Code point offsets of the most recently indexed string, so `s[i]` in a loop stays O(1) per access.
    private String cpStr;
    private int[] cpOffsets; // null when cpStr has no surrogate pairs (then offsets equal indexes)
    private int cpCount;

    private void codePoints(String s) {
        if (s == cpStr) return;
        int n = s.codePointCount(0, s.length());
        int[] off = null;
        if (n != s.length()) {
            off = new int[n + 1];
            for (int i = 0, k = 0; i < s.length(); k++) { off[k] = i; i += Character.charCount(s.codePointAt(i)); }
            off[n] = s.length();
        }
        cpStr = s;
        cpOffsets = off;
        cpCount = n;
    }

    private int cpOffset(int k) { return cpOffsets == null ? k : cpOffsets[k]; }

    /** Orders strings by code point, as Python does (UTF-16 order puts U+FFFF after every emoji). */
    static int compareCodePoints(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i), y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    }

    int listIndex(List<?> l, Object k, int line) { return (int) checkedIndex(l.size(), k, line); }

    private static long checkedIndex(long size, Object k, int line) {
        if (k instanceof Boolean b) k = b ? 1L : 0L;
        if (!(k instanceof Long i)) throw new PyException("TypeError", "indices must be integers", line);
        long idx = i < 0 ? i + size : i;
        if (idx < 0 || idx >= size) throw new PyException("IndexError", "index out of range", line);
        return idx;
    }

    Object hashable(Object k) {
        if (k instanceof Map || (k instanceof List && !(k instanceof PyTuple))) throw new PyException("TypeError", "unhashable type: '" + typeName(k) + "'");
        if (k instanceof PyTuple t) requireHashable(t, new java.util.IdentityHashMap<>());
        if (k instanceof Boolean b) return b ? 1L : 0L;
        // Only floats that are exactly an int in range become that int: 1e19 must not collide with 2**63 - 1.
        if (k instanceof Double d && d == Math.rint(d) && d >= -0x1p63 && d < 0x1p63) return (long) (double) d;
        return k;
    }

    /** A tuple is hashable only if everything in it is (no list or dict at any depth), as in Python. */
    private void requireHashable(PyTuple t, java.util.IdentityHashMap<Object, Boolean> seen) {
        if (seen.put(t, Boolean.TRUE) != null) return; // aliased sub-tuples are checked once
        for (Object o : t) {
            tick();
            if (o instanceof PyTuple inner) requireHashable(inner, seen);
            else if (o instanceof List || o instanceof Map) throw new PyException("TypeError", "unhashable type: '" + typeName(o) + "'");
        }
    }

    Iterable<Object> iterate(Object o) {
        if (o instanceof PyRange r) return () -> {
            java.util.Iterator<Object> it = r.iterator();
            return new java.util.Iterator<>() {
                public boolean hasNext() { return it.hasNext(); }
                public Object next() { tick(); return it.next(); }
            };
        };
        if (o instanceof List<?> l) { @SuppressWarnings("unchecked") List<Object> lo = new ArrayList<>((List<Object>) l); return charged(lo); }
        if (o instanceof Map<?, ?> m) return charged(new ArrayList<>(m.keySet()));
        if (o instanceof String s) {
            List<Object> r = new ArrayList<>();
            s.codePoints().forEach(cp -> r.add(new String(Character.toChars(cp))));
            return charged(r);
        }
        throw new PyException("TypeError", "'" + typeName(o) + "' object is not iterable");
    }

    /** Every element handed out costs a step, so builtins that walk a collection are bounded by the step limit too. */
    private Iterable<Object> charged(List<Object> snapshot) {
        return () -> new java.util.Iterator<>() {
            int i = 0;
            public boolean hasNext() { return i < snapshot.size(); }
            public Object next() {
                if (i >= snapshot.size()) throw new NoSuchElementException();
                tick();
                return snapshot.get(i++);
            }
        };
    }

    // ---- value helpers ----------------------------------------------

    static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Long l) return l != 0;
        if (v instanceof Double d) return d != 0;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof List<?> l) return !l.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        if (v instanceof PyRange r) return r.size() > 0;
        return true;
    }

    static String typeName(Object v) {
        if (v == null) return "NoneType";
        if (v instanceof Boolean) return "bool";
        if (v instanceof Long) return "int";
        if (v instanceof Double) return "float";
        if (v instanceof String) return "str";
        if (v instanceof PyTuple) return "tuple";
        if (v instanceof List) return "list";
        if (v instanceof Map) return "dict";
        if (v instanceof PyRange) return "range";
        if (v instanceof PyError) return "exception";
        if (v instanceof Native n) return n.typeName();
        return "function";
    }

    static String str(Object v) { return v instanceof String s ? s : repr(v); }

    static String repr(Object v) {
        StringBuilder sb = new StringBuilder();
        repr(v, sb, new java.util.IdentityHashMap<>());
        return sb.toString();
    }

    /** Charged per element and size-checked as it grows; a container inside itself prints as [...] / {...}. */
    private static void repr(Object v, StringBuilder sb, java.util.IdentityHashMap<Object, Boolean> path) {
        charge();
        checkBuilt(sb);
        if (v == null) { sb.append("None"); return; }
        if (v instanceof Boolean b) { sb.append(b ? "True" : "False"); return; }
        if (v instanceof Double d) { sb.append(fmtDouble(d)); return; }
        if (v instanceof String s) { sb.append('\'').append(s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")).append('\''); return; }
        if (v instanceof List<?> || v instanceof Map<?, ?>) {
            if (path.put(v, Boolean.TRUE) != null) { sb.append(v instanceof Map ? "{...}" : v instanceof PyTuple ? "(...)" : "[...]"); return; }
            try {
                if (v instanceof PyTuple t) {
                    sb.append('(');
                    for (int i = 0; i < t.size(); i++) { if (i > 0) sb.append(", "); repr(t.get(i), sb, path); }
                    sb.append(t.size() == 1 ? ",)" : ")");
                } else if (v instanceof List<?> l) {
                    sb.append('[');
                    for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(", "); repr(l.get(i), sb, path); }
                    sb.append(']');
                } else {
                    sb.append('{');
                    boolean first = true;
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                        if (!first) sb.append(", ");
                        first = false;
                        repr(e.getKey(), sb, path);
                        sb.append(": ");
                        repr(e.getValue(), sb, path);
                    }
                    sb.append('}');
                }
            } finally {
                path.remove(v);
            }
            return;
        }
        if (v instanceof PyRange r) { sb.append("range(").append(r.start()).append(", ").append(r.stop()).append(r.step() != 1 ? ", " + r.step() : "").append(')'); return; }
        if (v instanceof PyError e) { sb.append(e.message); return; }
        sb.append(v);
    }

    /** COBOL-style fixed-point: operands are taken as their decimal literals and combined exactly, so 0.1 + 0.2 == 0.3. */
    private static double fixed(double p, double q, char op) {
        if (Double.isNaN(p) || Double.isNaN(q) || Double.isInfinite(p) || Double.isInfinite(q)) {
            return switch (op) { case '+' -> p + q; case '-' -> p - q; default -> p * q; };
        }
        BigDecimal x = BigDecimal.valueOf(p), y = BigDecimal.valueOf(q);
        return (switch (op) { case '+' -> x.add(y); case '-' -> x.subtract(y); default -> x.multiply(y); }).doubleValue();
    }

    static String fmtDouble(double d) {
        if (Double.isNaN(d)) return "nan";
        if (Double.isInfinite(d)) return d > 0 ? "inf" : "-inf";
        if (d == Math.rint(d) && Math.abs(d) < 1e16) return new BigDecimal(d).toBigInteger() + ".0";
        String s = Double.toString(d);
        return s.contains("E") ? s.replace("E", "e").replaceFirst("e(\\d)", "e+$1") : s;
    }

    Limits limits() { return limits; }

    long remainingMillis() { return deadline == Long.MAX_VALUE ? Long.MAX_VALUE : (deadline - System.nanoTime()) / 1_000_000L; }
}
