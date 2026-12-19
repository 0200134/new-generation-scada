package com.snoak.py;

import com.snoak.py.Ast.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded model checker for contracts. Every top-level function that has {@code requires}/{@code ensures}/
 * {@code invariant}/{@code decreases} clauses is run on <em>every</em> combination of int arguments in
 * {@code [-bound, bound]}; inputs that violate the function's own precondition are skipped. Surviving inputs must
 * satisfy all postconditions, invariants and variants and raise no other error. This is exhaustive within the
 * bound only, so a clean result is {@link Status#HOLDS_WITHIN_BOUND}, not a proof for all inputs.
 */
public final class Verifier {
    private Verifier() {}

    public enum Status {
        /** Every input in range was checked and no contract was violated. */
        HOLDS_WITHIN_BOUND,
        /** A postcondition, invariant, variant or a callee's precondition failed; see the counterexample. */
        VIOLATED,
        /** The function raised an unexpected error (e.g. ZeroDivisionError) on a precondition-satisfying input. */
        FAILS,
        /** Nothing conclusive: too many inputs, budget exhausted, non-int parameters or vacuous precondition. */
        UNKNOWN
    }

    public record Verification(String function, Status status, String detail, int line) {}

    static final int MAX_COMBINATIONS = 50_000;
    static final int MAX_BOUND = 100;

    static List<Verification> verify(String source, int bound, Limits budget) {
        if (bound < 0 || bound > MAX_BOUND) throw new PyException("ValueError", "bound must be between 0 and " + MAX_BOUND);
        List<Stmt> program = new Parser(source).parseProgram();
        List<Stmt> defs = program.stream().filter(s -> s instanceof Def).toList();
        List<Verification> out = new ArrayList<>();
        for (Stmt st : defs) {
            Def d = (Def) st;
            if (!hasContracts(d)) continue;
            out.add(verifyOne(d, defs, bound, budget));
        }
        return out;
    }

    private static boolean hasContracts(Def d) {
        return !d.requires().isEmpty() || !d.ensures().isEmpty() || loopContracts(d.body());
    }

    private static boolean loopContracts(List<Stmt> body) {
        for (Stmt s : body) {
            boolean hit = switch (s) {
                case While w -> !w.invariants().isEmpty() || w.decreases() != null || loopContracts(w.body());
                case For f -> !f.invariants().isEmpty() || loopContracts(f.body());
                case If i -> loopContracts(i.then()) || loopContracts(i.orElse());
                case Try t -> loopContracts(t.body()) || t.handlers().stream().anyMatch(h -> loopContracts(h.body()))
                        || (t.orelse() != null && loopContracts(t.orelse())) || (t.fin() != null && loopContracts(t.fin()));
                default -> false;
            };
            if (hit) return true;
        }
        return false;
    }

    private static Verification verifyOne(Def d, List<Stmt> defs, int bound, Limits budget) {
        int k = d.params().size();
        double combos = Math.pow(2 * bound + 1, k);
        if (combos > MAX_COMBINATIONS) {
            return new Verification(d.name(), Status.UNKNOWN, "too many input combinations (" + (long) combos
                    + " > " + MAX_COMBINATIONS + "); lower the bound", d.line());
        }
        Interpreter in = new Interpreter(budget, new StringBuilder(), java.util.Map.of());
        Interpreter.PyFunction fn;
        try {
            in.run(defs);
            // Re-bind this very def last: when a name is defined twice, the function carrying these contracts is the
            // one to check, not whichever definition happened to come last in the file.
            in.run(List.of(d));
            if (!(in.globals().get(d.name()) instanceof Interpreter.PyFunction f)) {
                return new Verification(d.name(), Status.UNKNOWN, "not a plain function", d.line());
            }
            fn = f;
        } catch (PyException e) {
            return new Verification(d.name(), Status.UNKNOWN, "could not load definitions: " + e.getMessage(), d.line());
        }
        long[] idx = new long[k];
        java.util.Arrays.fill(idx, -bound);
        long checked = 0, skipped = 0, inconclusive = 0;
        String lastInconclusive = null, firstInconclusiveCall = null;
        int total = (int) combos;
        for (int n = 0; n < total; n++) {
            List<Object> args = new ArrayList<>();
            for (long v : idx) args.add(v);
            try {
                // Inputs outside the function's own precondition are skipped up front, so any PreconditionError
                // raised while it runs comes from a call it makes (itself included) and is a real violation.
                if (!fn.admits(args)) {
                    skipped++;
                } else {
                    fn.call(args);
                    checked++;
                }
            } catch (PyException e) {
                String call = d.name() + "(" + String.join(", ", args.stream().map(Interpreter::repr).toList()) + ")";
                switch (e.kind()) {
                    case "PreconditionError", "PostconditionError", "InvariantError", "VariantError" ->
                        { return new Verification(d.name(), Status.VIOLATED, call + ": " + e.getMessage(), d.line()); }
                    case "LimitError" ->
                        { return new Verification(d.name(), Status.UNKNOWN, "verification budget exhausted after " + n + " inputs", d.line()); }
                    case "TypeError", "NameError", "AttributeError" -> {
                        inconclusive++;
                        lastInconclusive = e.getMessage();
                        if (firstInconclusiveCall == null) firstInconclusiveCall = call + ": " + e.getMessage();
                    }
                    default -> { return new Verification(d.name(), Status.FAILS, call + ": " + e.getMessage(), d.line()); }
                }
            } catch (StackOverflowError | RuntimeException e) {
                return new Verification(d.name(), Status.FAILS, "recursion depth or internal error on " + args, d.line());
            }
            for (int i = k - 1; i >= 0; i--) {
                if (++idx[i] <= bound) break;
                idx[i] = -bound;
            }
        }
        if (checked == 0) {
            String why = inconclusive > 0 ? "parameters are probably not ints (" + lastInconclusive + ")"
                    : "no input within the bound satisfies the preconditions (vacuous)";
            return new Verification(d.name(), Status.UNKNOWN, why, d.line());
        }
        // Some int inputs ran cleanly, so the parameters are ints: a type or name error on another admitted input is a
        // real failure of the function, not a sign that it expects other types.
        if (inconclusive > 0) return new Verification(d.name(), Status.FAILS, firstInconclusiveCall, d.line());
        return new Verification(d.name(), Status.HOLDS_WITHIN_BOUND,
                checked + " inputs checked, " + skipped + " skipped by precondition, bound " + bound, d.line());
    }
}
