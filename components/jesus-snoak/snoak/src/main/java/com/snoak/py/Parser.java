package com.snoak.py;

import com.snoak.py.Ast.*;
import com.snoak.py.Lexer.T;
import com.snoak.py.Lexer.Token;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Recursive-descent parser producing an AST from tokens. */
final class Parser {
    private final List<Token> toks;
    private int p;

    Parser(String src) { this.toks = Macros.expand(new Lexer(src).lex()); }

    List<Stmt> parseProgram() {
        List<Stmt> out = new ArrayList<>();
        while (peek().type() != T.EOF) {
            if (peek().type() == T.NEWLINE) { p++; continue; }
            statement(out);
        }
        return out;
    }

    /** Parses an f-string replacement field; it starts at the enclosing parser's depth, so f-strings share one nesting cap. */
    static Expr parseExpression(String src, int line, int enclosingNesting) {
        Parser ps = new Parser(src.strip());
        ps.nesting = enclosingNesting;
        Expr e = ps.exprList();
        if (ps.peek().type() != T.NEWLINE && ps.peek().type() != T.EOF) throw ps.err("invalid expression in f-string");
        return e;
    }

    private Token peek() { return toks.get(p); }
    private Token next() { return toks.get(p++); }
    private boolean at(String s) { return peek().is(s); }
    private boolean accept(String s) { if (at(s)) { p++; return true; } return false; }

    private PyException err(String msg) { return new PyException("SyntaxError", msg, peek().line()); }

    private Token expect(String s) {
        if (!at(s)) throw err("expected '" + s + "' but found '" + peek().text() + "'");
        return next();
    }

    private String ident() {
        if (peek().type() != T.NAME) throw err("expected identifier");
        return next().text();
    }

    private void endSimple() {
        if (peek().type() == T.NEWLINE) p++;
        else if (peek().type() != T.EOF && !at(";")) throw err("unexpected '" + peek().text() + "'");
    }

    private List<Stmt> block() {
        Ctx saved = cur;
        cur = next;
        next = Ctx.NONE;
        try {
            return blockBody();
        } finally {
            cur = saved;
        }
    }

    private List<Stmt> blockBody() {
        expect(":");
        List<Stmt> body = new ArrayList<>();
        if (peek().type() == T.NEWLINE) {
            p++;
            if (peek().type() != T.INDENT) throw err("expected an indented block");
            p++;
            while (peek().type() != T.DEDENT && peek().type() != T.EOF) {
                if (peek().type() == T.NEWLINE) { p++; continue; }
                statement(body);
            }
            if (peek().type() == T.DEDENT) p++;
        } else {
            statement(body);
        }
        return body;
    }

    private enum Ctx { NONE, DEF, LOOP }
    private Ctx cur = Ctx.NONE, next = Ctx.NONE;
    private static final Set<String> CONTRACT_WORDS = Set.of("requires", "ensures", "invariant", "decreases");

    // Contract clauses read like `requires x >= 0`; the following token can never continue a normal expression statement.
    private boolean contractAhead() {
        Token t = peek();
        if (t.type() != T.NAME || !CONTRACT_WORDS.contains(t.text()) || p + 1 >= toks.size()) return false;
        Token n = toks.get(p + 1);
        return n.type() == T.NAME || n.type() == T.NUM || n.type() == T.STR || n.type() == T.FSTR
                || (n.type() == T.KW && Set.of("not", "True", "False", "None", "lambda").contains(n.text()));
    }

    private Stmt contractStmt() {
        Token kw = next();
        boolean fn = kw.text().equals("requires") || kw.text().equals("ensures");
        if (cur != (fn ? Ctx.DEF : Ctx.LOOP)) {
            throw new PyException("SyntaxError", "'" + kw.text() + "' is only allowed directly in a "
                    + (fn ? "function" : "loop") + " body", kw.line());
        }
        int from = p;
        Expr e = expr();
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < p; i++) {
            Token k = toks.get(i);
            if (sb.length() > 0) sb.append(' ');
            sb.append(switch (k.type()) {
                case NUM -> k.text().substring(1);
                case STR -> "'" + k.text() + "'";
                default -> k.text();
            });
        }
        endSimple();
        return new ContractStmt(kw.text(), new Contract(e, sb.toString(), kw.line()));
    }

    // break/continue need an enclosing loop and return an enclosing function; a def resets the loop context.
    private int loopDepth, funcDepth;

    private List<Stmt> loopBlock() {
        next = Ctx.LOOP;
        loopDepth++;
        try { return block(); } finally { loopDepth--; }
    }

    /** Moves contract statements of the two given kinds out of a body. */
    private static List<Stmt> splitContracts(List<Stmt> raw, List<Contract> first, List<Contract> second, String k1, String k2) {
        List<Stmt> body = new ArrayList<>();
        for (Stmt st : raw) {
            if (st instanceof ContractStmt cs) (cs.kind().equals(k1) ? first : second).add(cs.contract());
            else body.add(st);
        }
        return body;
    }

    /** {@code @d1 @d2 def f} desugars to {@code def f} followed by {@code f = d1(d2(f))}. */
    private void decorated(List<Stmt> out) {
        List<Expr> decorators = new ArrayList<>();
        while (accept("@")) {
            decorators.add(expr());
            if (peek().type() != T.NEWLINE) throw err("expected newline after decorator");
            p++;
        }
        if (!(peek().type() == T.KW && peek().text().equals("def"))) throw err("decorators must be followed by 'def'");
        p++;
        Def d = (Def) def();
        out.add(d);
        Expr value = new Name(d.name(), d.line());
        for (int i = decorators.size() - 1; i >= 0; i--) value = new Call(decorators.get(i), List.of(value), d.line());
        out.add(new Assign(new Name(d.name(), d.line()), value, d.line()));
    }

    private void statement(List<Stmt> out) {
        Token t = peek();
        int line = t.line();
        if (contractAhead()) { out.add(contractStmt()); return; }
        if (at("@")) { decorated(out); return; }
        if (t.type() == T.KW) {
            switch (t.text()) {
                case "if" -> { p++; out.add(ifRest()); return; }
                case "while" -> {
                    p++;
                    Expr c = expr();
                    List<Contract> inv = new ArrayList<>(), dec = new ArrayList<>();
                    List<Stmt> body = splitContracts(loopBlock(), inv, dec, "invariant", "decreases");
                    if (dec.size() > 1) throw err("at most one 'decreases' clause per loop");
                    out.add(new While(c, body, inv, dec.isEmpty() ? null : dec.get(0)));
                    return;
                }
                case "for" -> {
                    p++;
                    Expr target = targetList();
                    expect("in");
                    Expr iter = exprList();
                    List<Contract> inv = new ArrayList<>(), none = new ArrayList<>();
                    List<Stmt> body = splitContracts(loopBlock(), inv, none, "invariant", "decreases");
                    if (!none.isEmpty()) throw err("'decreases' is only allowed on while loops (for loops always terminate)");
                    out.add(new For(target, iter, body, line, inv));
                    return;
                }
                case "def" -> { p++; out.add(def()); return; }
                case "try" -> { p++; out.add(tryStmt()); return; }
                default -> { }
            }
        }
        while (true) {
            out.add(simple());
            if (accept(";")) {
                if (peek().type() == T.NEWLINE || peek().type() == T.EOF) { endSimple(); return; }
                continue;
            }
            endSimple();
            return;
        }
    }

    private Stmt ifRest() {
        Expr c = expr();
        List<Stmt> then = block();
        List<Stmt> orElse = new ArrayList<>();
        if (accept("elif")) orElse.add(ifRest());
        else if (accept("else")) orElse = block();
        return new If(c, then, orElse);
    }

    private Stmt def() {
        int line = peek().line();
        String name = ident();
        Set<String> declared = new HashSet<>();
        if (accept("<")) {
            List<String[]> bounds = new ArrayList<>();
            while (!at(">")) {
                String lt = lifetime();
                if (!declared.add(lt)) throw err("lifetime name '" + lt + " declared twice");
                if (accept(":")) {
                    do { bounds.add(new String[]{lt, lifetime()}); } while (accept("+"));
                }
                if (!accept(",")) break;
            }
            expect(">");
            for (String[] b : bounds) {
                if (!declared.contains(b[1]) && !builtinLifetime(b[1])) throw err("use of undeclared lifetime name '" + b[1]);
            }
        }
        expect("(");
        List<String> params = new ArrayList<>();
        List<Expr> defaults = new ArrayList<>();
        Set<String> paramLifetimes = new HashSet<>();
        int refParams = 0;
        while (!at(")")) {
            params.add(ident());
            if (accept(":") && annotation(declared, paramLifetimes) != null) refParams++;
            defaults.add(accept("=") ? expr() : null);
            if (!accept(",")) break;
        }
        expect(")");
        if (accept("->")) {
            Set<String> used = new HashSet<>();
            String ret = annotation(declared, used);
            if (ret != null && ret.isEmpty() && refParams != 1) {
                throw err("missing lifetime specifier in return type: " + (refParams == 0 ? "no reference parameter to borrow from"
                        : "cannot infer which of the " + refParams + " reference parameters to borrow from"));
            }
            for (String u : used) {
                if (!builtinLifetime(u) && !paramLifetimes.contains(u)) {
                    throw err("lifetime '" + u + " in return type is not bound to any parameter");
                }
            }
        }
        next = Ctx.DEF;
        List<Contract> req = new ArrayList<>(), ens = new ArrayList<>();
        int savedLoops = loopDepth;
        loopDepth = 0;
        funcDepth++;
        List<Stmt> body;
        try {
            body = splitContracts(block(), req, ens, "requires", "ensures");
        } finally {
            funcDepth--;
            loopDepth = savedLoops;
        }
        return new Def(name, params, defaults, body, req, ens, line);
    }

    private static boolean builtinLifetime(String lt) { return lt.equals("static") || lt.equals("_"); }

    private String lifetime() {
        if (peek().type() != T.LIFETIME) throw err("expected lifetime like 'a");
        return next().text();
    }

    /**
     * Parses a type annotation, optionally a reference {@code &['a] [mut] type}. Lifetimes are checked against the
     * declared set and recorded in {@code used}; they are erased at runtime. Returns null for a non-reference type,
     * otherwise the lifetime name ("" when elided).
     */
    private String annotation(Set<String> declared, Set<String> used) {
        String result = null;
        if (accept("&")) {
            result = "";
            if (peek().type() == T.LIFETIME) {
                result = next().text();
                if (!declared.contains(result) && !builtinLifetime(result)) throw err("use of undeclared lifetime name '" + result);
                used.add(result);
            }
            if (peek().type() == T.NAME && peek().text().equals("mut")) p++;
        }
        expr();
        return result;
    }

    private Stmt tryStmt() {
        List<Stmt> body = block();
        List<Handler> handlers = new ArrayList<>();
        List<Stmt> orelse = null, fin = null;
        while (accept("except")) {
            List<String> types = new ArrayList<>();
            String var = null;
            if (!at(":")) {
                if (accept("(")) {
                    do { types.add(ident()); } while (accept(",") && !at(")"));
                    expect(")");
                } else types.add(ident());
                if (accept("as")) var = ident();
            }
            handlers.add(new Handler(types, var, block()));
            if (types.isEmpty() && at("except")) throw err("bare 'except:' must be the last handler");
        }
        if (!handlers.isEmpty() && accept("else")) orelse = block();
        if (accept("finally")) fin = block();
        if (handlers.isEmpty() && fin == null) throw err("try requires except or finally");
        return new Try(body, handlers, orelse, fin);
    }

    private Stmt simple() {
        Token t = peek();
        int line = t.line();
        if (t.type() == T.KW) {
            switch (t.text()) {
                case "pass" -> { p++; return new Pass(); }
                case "break" -> {
                    if (loopDepth == 0) throw err("'break' outside loop");
                    p++;
                    return new Break();
                }
                case "continue" -> {
                    if (loopDepth == 0) throw err("'continue' not properly in loop");
                    p++;
                    return new Continue();
                }
                case "return" -> {
                    if (funcDepth == 0) throw err("'return' outside function");
                    p++;
                    boolean none = peek().type() == T.NEWLINE || peek().type() == T.EOF || at(";");
                    return new Return(none ? null : exprList());
                }
                case "raise" -> {
                    p++;
                    boolean none = peek().type() == T.NEWLINE || peek().type() == T.EOF || at(";");
                    Expr v = none ? null : expr();
                    if (v != null && peek().type() == T.NAME && peek().text().equals("from")) { p++; expr(); }
                    return new Raise(v, line);
                }
                case "assert" -> {
                    p++;
                    Expr cond = expr();
                    return new Assert(cond, accept(",") ? expr() : null, line);
                }
                default -> { }
            }
        }
        Expr e = exprList();
        if (at("=")) {
            List<Expr> chain = new ArrayList<>(List.of(e));
            while (accept("=")) chain.add(exprList());
            Expr value = chain.remove(chain.size() - 1);
            // a = b = v assigns right-to-left via nested statements is unnecessary; evaluate once
            Stmt first = new Assign(chain.get(0), value, line);
            if (chain.size() == 1) { checkTarget(chain.get(0)); return first; }
            throw err("chained assignment is not supported");
        }
        for (String op : new String[]{"+=", "-=", "*=", "/=", "//=", "%=", "**="}) {
            if (at(op)) {
                p++;
                checkTarget(e);
                return new AugAssign(e, op.substring(0, op.length() - 1), exprList(), line);
            }
        }
        return new ExprStmt(e);
    }

    private void checkTarget(Expr e) {
        if (e instanceof Name || e instanceof Index) return;
        if (e instanceof Tuple tu) { tu.items().forEach(this::checkTarget); return; }
        throw err("cannot assign to expression");
    }

    private Expr targetList() {
        Expr first = postfix();
        if (!at(",")) { checkTarget(first); return first; }
        List<Expr> items = new ArrayList<>(List.of(first));
        while (accept(",")) { if (at("in")) break; items.add(postfix()); }
        Expr t = new Tuple(items);
        checkTarget(t);
        return t;
    }

    private Expr exprList() {
        Expr first = expr();
        if (!at(",")) return first;
        List<Expr> items = new ArrayList<>(List.of(first));
        while (accept(",")) {
            if (peek().type() == T.NEWLINE || peek().type() == T.EOF || at("=") || at(")")) break;
            items.add(expr());
        }
        return new Tuple(items);
    }

    private static final int MAX_NESTING = 100;
    private int nesting;

    /** One level of recursive descent; every self-recursive expression rule goes through here, so the cap holds for all. */
    private void enter() {
        if (++nesting > MAX_NESTING) throw err("expression nested too deeply");
    }

    Expr expr() {
        enter();
        try {
            return exprInner();
        } finally {
            nesting--;
        }
    }

    private Expr exprInner() {
        if (at("lambda")) {
            p++;
            List<String> params = new ArrayList<>();
            while (!at(":")) { params.add(ident()); if (!accept(",")) break; }
            expect(":");
            return new Lambda(params, expr());
        }
        Expr a = or();
        if (accept("if")) {
            Expr c = or();
            expect("else");
            return new IfExp(c, a, expr());
        }
        return a;
    }

    private Expr or() {
        Expr l = and();
        while (accept("or")) l = new Logic(false, l, and());
        return l;
    }

    private Expr and() {
        Expr l = not();
        while (accept("and")) l = new Logic(true, l, not());
        return l;
    }

    private Expr not() {
        if (!at("not")) return comparison();
        enter();
        try { int line = next().line(); return new Un("not", not(), line); } finally { nesting--; }
    }

    private Expr comparison() {
        Expr first = arith();
        List<String> ops = new ArrayList<>();
        List<Expr> rest = new ArrayList<>();
        int line = peek().line();
        while (true) {
            String op = null;
            if (at("==") || at("!=") || at("<") || at(">") || at("<=") || at(">=")) op = next().text();
            else if (at("in")) { p++; op = "in"; }
            else if (at("not") && toks.get(p + 1).is("in")) { p += 2; op = "not in"; }
            else if (at("is")) { p++; op = accept("not") ? "is not" : "is"; }
            if (op == null) break;
            ops.add(op);
            rest.add(arith());
        }
        return ops.isEmpty() ? first : new Compare(first, ops, rest, line);
    }

    private Expr arith() {
        Expr l = term();
        while (at("+") || at("-")) { Token o = next(); l = new Bin(o.text(), l, term(), o.line()); }
        return l;
    }

    private Expr term() {
        Expr l = unary();
        while (at("*") || at("/") || at("//") || at("%")) { Token o = next(); l = new Bin(o.text(), l, unary(), o.line()); }
        return l;
    }

    private Expr unary() {
        if (at("-") || at("+")) {
            enter();
            try { Token o = next(); return new Un(o.text(), unary(), o.line()); } finally { nesting--; }
        }
        return power();
    }

    private Expr power() {
        Expr base = postfix();
        if (!at("**")) return base;
        enter();
        try { Token o = next(); return new Bin("**", base, unary(), o.line()); } finally { nesting--; }
    }

    private Expr postfix() {
        Expr e = atom();
        while (true) {
            int line = peek().line();
            if (accept("(")) {
                List<Expr> args = new ArrayList<>();
                while (!at(")")) { args.add(expr()); if (!accept(",")) break; }
                expect(")");
                e = new Call(e, args, line);
            } else if (accept("[")) {
                Expr idx = slice();
                expect("]");
                e = new Index(e, idx, line);
            } else if (accept(".")) {
                e = new Attr(e, ident(), line);
            } else return e;
        }
    }

    // A dedicated node rather than a call to the `slice` global, so a script that rebinds `slice` keeps working slices.
    private Expr slice() {
        Expr lo = at(":") ? null : expr();
        if (!at(":")) return lo;
        p++;
        Expr hi = at(":") || at("]") ? null : expr();
        Expr step = null;
        if (accept(":")) step = at("]") ? null : expr();
        return new Slice(lo, hi, step);
    }

    private Expr atom() {
        Token t = next();
        switch (t.type()) {
            case NUM -> {
                String s = t.text().substring(1);
                try {
                    return new Const(t.text().charAt(0) == 'f' ? (Object) Double.parseDouble(s) : (Object) Long.parseLong(s));
                } catch (NumberFormatException e) {
                    throw new PyException("SyntaxError", "invalid number " + s, t.line());
                }
            }
            case STR -> {
                StringBuilder sb = new StringBuilder(t.text());
                while (peek().type() == T.STR) sb.append(next().text());
                return new Const(sb.toString());
            }
            case FSTR -> { return fstring(t); }
            case NAME -> { return new Name(t.text(), t.line()); }
            case KW -> {
                switch (t.text()) {
                    case "True" -> { return new Const(Boolean.TRUE); }
                    case "False" -> { return new Const(Boolean.FALSE); }
                    case "None" -> { return new Const(null); }
                    default -> { }
                }
            }
            case OP -> {
                if (t.text().equals("(")) {
                    if (accept(")")) return new Tuple(new ArrayList<>());
                    Expr e = expr();
                    if (at(",")) {
                        List<Expr> items = new ArrayList<>(List.of(e));
                        while (accept(",")) { if (at(")")) break; items.add(expr()); }
                        e = new Tuple(items);
                    }
                    expect(")");
                    return e;
                }
                if (t.text().equals("[")) {
                    List<Expr> items = new ArrayList<>();
                    if (!at("]")) {
                        Expr first = expr();
                        if (at("for")) {
                            Expr c = new Comp("list", null, first, compClauses(), t.line());
                            expect("]");
                            return c;
                        }
                        items.add(first);
                        while (accept(",")) { if (at("]")) break; items.add(expr()); }
                    }
                    expect("]");
                    return new ListLit(items);
                }
                if (t.text().equals("{")) {
                    List<Expr> ks = new ArrayList<>(), vs = new ArrayList<>();
                    while (!at("}")) {
                        ks.add(expr());
                        expect(":");
                        vs.add(expr());
                        if (ks.size() == 1 && at("for")) {
                            Expr c = new Comp("dict", ks.get(0), vs.get(0), compClauses(), t.line());
                            expect("}");
                            return c;
                        }
                        if (!accept(",")) break;
                    }
                    expect("}");
                    return new DictLit(ks, vs);
                }
            }
            default -> { }
        }
        throw new PyException("SyntaxError", "unexpected '" + t.text() + "'", t.line());
    }

    private List<CompClause> compClauses() {
        List<CompClause> cs = new ArrayList<>();
        while (accept("for")) {
            Expr target = targetList();
            expect("in");
            Expr iter = or();
            Expr cond = accept("if") ? or() : null;
            cs.add(new CompClause(target, iter, cond));
            if (cs.size() > 8) throw err("too many comprehension clauses");
        }
        return cs;
    }

    private Expr fstring(Token t) {
        String s = t.text();
        List<Object> parts = new ArrayList<>();
        StringBuilder lit = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{' && i + 1 < s.length() && s.charAt(i + 1) == '{') { lit.append('{'); i++; }
            else if (c == '}' && i + 1 < s.length() && s.charAt(i + 1) == '}') { lit.append('}'); i++; }
            else if (c == '{') {
                int depth = 1, j = i + 1;
                while (j < s.length() && depth > 0) {
                    if (s.charAt(j) == '{') depth++;
                    else if (s.charAt(j) == '}') depth--;
                    j++;
                }
                if (depth != 0) throw new PyException("SyntaxError", "unterminated f-string expression", t.line());
                if (!lit.isEmpty()) { parts.add(lit.toString()); lit.setLength(0); }
                parts.add(parseExpression(s.substring(i + 1, j - 1), t.line(), nesting));
                i = j - 1;
            } else lit.append(c);
        }
        if (!lit.isEmpty()) parts.add(lit.toString());
        return new FString(parts);
    }
}
