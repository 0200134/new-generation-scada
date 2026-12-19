package com.snoak.py;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/** Converts Python-style source (indentation-significant) into tokens. */
final class Lexer {
    enum T { NUM, STR, FSTR, NAME, KW, OP, NEWLINE, INDENT, DEDENT, EOF, LIFETIME }

    record Token(T type, String text, int line) {
        boolean is(String s) { return (type == T.OP || type == T.KW) && text.equals(s); }
    }

    static final Set<String> KEYWORDS = Set.of("def", "return", "if", "elif", "else", "while", "for", "in",
            "break", "continue", "pass", "and", "or", "not", "True", "False", "None", "try", "except",
            "finally", "raise", "as", "lambda", "is", "assert");
    private static final String[] OPS = {"**=", "//=", "==", "=>", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=",
            "**", "//", "->", "&", "@", "$", "!", "+", "-", "*", "/", "%", "<", ">", "=", "(", ")", "[", "]", "{", "}", ",", ":", ".", ";"};

    private final String src;
    private int pos;
    private int line = 1;
    private int depth;
    private final List<Token> out = new ArrayList<>();
    private final Deque<Integer> indents = new ArrayDeque<>();

    Lexer(String src) { this.src = src.replace("\r\n", "\n").replace('\r', '\n'); }

    List<Token> lex() {
        indents.push(0);
        boolean lineStart = true;
        while (pos < src.length()) {
            if (lineStart && depth == 0) {
                int col = 0;
                while (pos < src.length() && (src.charAt(pos) == ' ' || src.charAt(pos) == '\t')) {
                    col += src.charAt(pos) == '\t' ? 8 - col % 8 : 1;
                    pos++;
                }
                if (pos >= src.length()) break;
                char c = src.charAt(pos);
                if (c == '\n') { pos++; line++; continue; }
                if (c == '#') { skipComment(); continue; }
                if (col > indents.peek()) { indents.push(col); out.add(new Token(T.INDENT, "", line)); }
                while (col < indents.peek()) { indents.pop(); out.add(new Token(T.DEDENT, "", line)); }
                if (col != indents.peek()) throw new PyException("IndentationError", "inconsistent dedent", line);
                lineStart = false;
            }
            char c = src.charAt(pos);
            if (c == '\n') {
                pos++;
                if (depth == 0) { newline(); lineStart = true; }
                line++;
            } else if (c == ' ' || c == '\t') pos++;
            else if (c == '#') skipComment();
            else if (c == '\\' && pos + 1 < src.length() && src.charAt(pos + 1) == '\n') { pos += 2; line++; }
            else if (Character.isDigit(c) || (c == '.' && pos + 1 < src.length() && Character.isDigit(src.charAt(pos + 1)))) number();
            else if (c == '\'' && lifetimeAhead()) lifetime();
            else if (c == '"' || c == '\'') string(false);
            else if ((c == 'f' || c == 'F') && pos + 1 < src.length() && (src.charAt(pos + 1) == '"' || src.charAt(pos + 1) == '\'')) { pos++; string(true); }
            else if (Character.isLetter(c) || c == '_') name();
            else op();
        }
        if (!out.isEmpty() && out.get(out.size() - 1).type() != T.NEWLINE) newline();
        while (indents.peek() > 0) { indents.pop(); out.add(new Token(T.DEDENT, "", line)); }
        out.add(new Token(T.EOF, "", line));
        return out;
    }

    private void newline() {
        defLine = false;
        if (!out.isEmpty() && out.get(out.size() - 1).type() != T.NEWLINE) out.add(new Token(T.NEWLINE, "", line));
    }

    private boolean defLine;

    /** Rust-style lifetime ('a) is recognised only on a def line, where a string could not appear in that position. */
    private boolean lifetimeAhead() {
        if (!defLine || out.isEmpty() || pos + 1 >= src.length()) return false;
        char f = src.charAt(pos + 1);
        if (!(Character.isLetter(f) || f == '_')) return false;
        int e = pos + 1;
        while (e < src.length() && (Character.isLetterOrDigit(src.charAt(e)) || src.charAt(e) == '_')) e++;
        if (e < src.length() && src.charAt(e) == '\'') return false;
        Token prev = out.get(out.size() - 1);
        if (prev.is("&")) return true;
        if (!(prev.is("<") || prev.is(",") || prev.is(":"))) return false;
        while (e < src.length() && src.charAt(e) == ' ') e++;
        return e < src.length() && ",>:".indexOf(src.charAt(e)) >= 0;
    }

    private void lifetime() {
        int s = ++pos;
        while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
        out.add(new Token(T.LIFETIME, src.substring(s, pos), line));
    }

    private void skipComment() { while (pos < src.length() && src.charAt(pos) != '\n') pos++; }

    private void number() {
        int s = pos;
        boolean isFloat = false;
        while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
        if (pos < src.length() && src.charAt(pos) == '.') {
            isFloat = true; pos++;
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
        }
        if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            int save = pos; pos++;
            if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
            if (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                isFloat = true;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            } else pos = save;
        }
        String t = src.substring(s, pos).replace("_", "");
        out.add(new Token(T.NUM, isFloat ? "f" + t : "i" + t, line));
    }

    private void string(boolean fmt) {
        char q = src.charAt(pos);
        boolean triple = src.startsWith("" + q + q + q, pos);
        pos += triple ? 3 : 1;
        StringBuilder sb = new StringBuilder();
        int startLine = line;
        while (true) {
            if (pos >= src.length()) throw new PyException("SyntaxError", "unterminated string", startLine);
            char c = src.charAt(pos);
            if (triple ? src.startsWith("" + q + q + q, pos) : c == q) { pos += triple ? 3 : 1; break; }
            if (c == '\n') {
                if (!triple) throw new PyException("SyntaxError", "unterminated string", line);
                line++;
            }
            if (c == '\\' && pos + 1 < src.length()) {
                char n = src.charAt(pos + 1);
                pos += 2;
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case '0' -> sb.append('\0');
                    case '\n' -> line++;
                    case '\\', '\'', '"' -> sb.append(n);
                    default -> sb.append('\\').append(n);
                }
            } else { sb.append(c); pos++; }
        }
        out.add(new Token(fmt ? T.FSTR : T.STR, sb.toString(), line));
    }

    private void name() {
        int s = pos;
        while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
        String t = src.substring(s, pos);
        if (t.equals("def") && (out.isEmpty() || out.get(out.size() - 1).type() == T.NEWLINE
                || out.get(out.size() - 1).type() == T.INDENT || out.get(out.size() - 1).type() == T.DEDENT)) defLine = true;
        out.add(new Token(KEYWORDS.contains(t) ? T.KW : T.NAME, t, line));
    }

    private void op() {
        for (String o : OPS) {
            if (src.startsWith(o, pos)) {
                pos += o.length();
                if (o.equals("(") || o.equals("[") || o.equals("{")) depth++;
                if (o.equals(")") || o.equals("]") || o.equals("}")) depth = Math.max(0, depth - 1);
                out.add(new Token(T.OP, o, line));
                return;
            }
        }
        throw new PyException("SyntaxError", "unexpected character '" + src.charAt(pos) + "'", line);
    }
}
