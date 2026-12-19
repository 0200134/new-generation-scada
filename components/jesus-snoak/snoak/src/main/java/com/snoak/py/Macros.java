package com.snoak.py;

import com.snoak.py.Lexer.T;
import com.snoak.py.Lexer.Token;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Parse-time, token-level macros in the spirit of Rust's {@code macro_rules!}.
 * <pre>
 * macro square($x) =&gt; $x * $x     # one line, defined at statement start
 * print(square!(1 + 2))            # (1 + 2) * (1 + 2) -&gt; 9
 * </pre>
 * Each expansion and each substituted argument is parenthesised, so precedence never leaks. Expansion is bounded by
 * nesting depth and total token count, so recursive macros cannot run away. Macros are erased before parsing.
 */
final class Macros {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_TOKENS = 100_000;

    private record Macro(List<String> params, List<Token> template) {}

    private final Map<String, Macro> macros = new HashMap<>();

    static List<Token> expand(List<Token> toks) {
        Macros m = new Macros();
        List<Token> body = m.collect(toks);
        if (m.macros.isEmpty()) return toks;
        return m.expandAll(body, 0);
    }

    private static PyException err(String msg, int line) { return new PyException("SyntaxError", msg, line); }

    private static Token tok(List<Token> toks, int i) { return i < toks.size() ? toks.get(i) : toks.get(toks.size() - 1); }

    private static boolean op(Token t, String s) { return t.type() == T.OP && t.text().equals(s); }

    private List<Token> collect(List<Token> toks) {
        List<Token> out = new ArrayList<>();
        int i = 0, indent = 0;
        while (i < toks.size()) {
            Token t = toks.get(i);
            if (t.type() == T.INDENT) indent++;
            if (t.type() == T.DEDENT) indent--;
            boolean stmtStart = i == 0 || toks.get(i - 1).type() == T.NEWLINE || toks.get(i - 1).type() == T.INDENT
                    || toks.get(i - 1).type() == T.DEDENT;
            if (stmtStart && t.type() == T.NAME && t.text().equals("macro") && i + 2 < toks.size()
                    && toks.get(i + 1).type() == T.NAME && op(toks.get(i + 2), "(")) {
                if (indent > 0) throw err("macros must be defined at the top level", t.line());
                i = define(toks, i);
            } else {
                out.add(t);
                i++;
            }
        }
        return out;
    }

    /** Parses one definition starting at {@code i}; returns the index after its terminating NEWLINE. */
    private int define(List<Token> toks, int i) {
        int line = tok(toks, i).line();
        String name = tok(toks, i + 1).text();
        i += 3;
        List<String> params = new ArrayList<>();
        while (!op(tok(toks, i), ")")) {
            if (tok(toks, i).type() == T.EOF || tok(toks, i).type() == T.NEWLINE) throw err("unterminated macro parameter list", line);
            if (!params.isEmpty()) {
                if (!op(tok(toks, i), ",")) throw err("expected ',' in macro parameters", line);
                i++;
            }
            if (!op(tok(toks, i), "$") || tok(toks, i + 1).type() != T.NAME) throw err("macro parameters look like $x", line);
            String param = tok(toks, i + 1).text();
            if (params.contains(param)) throw err("duplicate macro parameter $" + param, line);
            params.add(param);
            i += 2;
        }
        i++;
        if (!op(tok(toks, i), "=>")) throw err("expected '=>' in macro definition", line);
        i++;
        List<Token> template = new ArrayList<>();
        while (tok(toks, i).type() != T.NEWLINE && tok(toks, i).type() != T.EOF) {
            Token t = tok(toks, i++);
            if (op(t, "$")) {
                Token n = tok(toks, i);
                if (n.type() != T.NAME || !params.contains(n.text())) throw err("unknown macro variable in '" + name + "'", line);
            }
            template.add(t);
        }
        if (template.isEmpty()) throw err("macro '" + name + "' has an empty body", line);
        if (macros.putIfAbsent(name, new Macro(params, template)) != null) throw err("macro '" + name + "' is already defined", line);
        return tok(toks, i).type() == T.NEWLINE ? i + 1 : i;
    }

    private List<Token> expandAll(List<Token> toks, int depth) {
        if (depth > MAX_DEPTH) throw err("macro expansion too deep", toks.isEmpty() ? 0 : toks.get(0).line());
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < toks.size()) {
            Token t = toks.get(i);
            Macro m = t.type() == T.NAME ? macros.get(t.text()) : null;
            if (m == null || i + 2 >= toks.size() || !op(toks.get(i + 1), "!") || !op(toks.get(i + 2), "(")) {
                out.add(t);
                i++;
                continue;
            }
            int close = matching(toks, i + 2);
            List<List<Token>> args = splitArgs(toks.subList(i + 3, close));
            if (args.size() != m.params().size()) {
                throw err("macro '" + t.text() + "' expects " + m.params().size() + " argument(s), got " + args.size(), t.line());
            }
            out.addAll(expandAll(substitute(m, args, t.line()), depth + 1));
            if (out.size() > MAX_TOKENS) throw err("macro expansion too large", t.line());
            i = close + 1;
        }
        return out;
    }

    private List<Token> substitute(Macro m, List<List<Token>> args, int line) {
        List<Token> r = new ArrayList<>();
        r.add(new Token(T.OP, "(", line));
        List<Token> tpl = m.template();
        for (int k = 0; k < tpl.size(); k++) {
            Token b = tpl.get(k);
            if (op(b, "$")) {
                List<Token> a = args.get(m.params().indexOf(tpl.get(++k).text()));
                r.add(new Token(T.OP, "(", line));
                for (Token x : a) r.add(new Token(x.type(), x.text(), line));
                r.add(new Token(T.OP, ")", line));
            } else {
                r.add(new Token(b.type(), b.text(), line));
            }
            if (r.size() > MAX_TOKENS) throw err("macro expansion too large", line);
        }
        r.add(new Token(T.OP, ")", line));
        return r;
    }

    private static int matching(List<Token> toks, int open) {
        int d = 0;
        for (int i = open; i < toks.size(); i++) {
            Token t = toks.get(i);
            if (t.type() == T.OP && (t.text().equals("(") || t.text().equals("[") || t.text().equals("{"))) d++;
            if (t.type() == T.OP && (t.text().equals(")") || t.text().equals("]") || t.text().equals("}"))) {
                if (--d == 0) return i;
            }
        }
        throw err("unterminated macro invocation", toks.get(open).line());
    }

    private static List<List<Token>> splitArgs(List<Token> toks) {
        List<List<Token>> args = new ArrayList<>();
        if (toks.isEmpty()) return args;
        List<Token> cur = new ArrayList<>();
        int d = 0;
        for (Token t : toks) {
            if (t.type() == T.OP) {
                switch (t.text()) {
                    case "(", "[", "{" -> d++;
                    case ")", "]", "}" -> d--;
                    case "," -> { if (d == 0) { args.add(cur); cur = new ArrayList<>(); continue; } }
                    default -> { }
                }
            }
            cur.add(t);
        }
        args.add(cur);
        for (List<Token> a : args) if (a.isEmpty()) throw err("empty macro argument", toks.get(0).line());
        return args;
    }
}
