package com.snoak.py;

import java.util.List;

/** AST node definitions. */
final class Ast {
    private Ast() {}

    sealed interface Expr permits Const, Name, Bin, Un, Logic, Compare, Call, Index, Slice, Attr, ListLit, DictLit,
            Tuple, IfExp, Lambda, FString, Comp {}

    /** One {@code for target in iter [if cond]} clause of a comprehension. */
    record CompClause(Expr target, Expr iter, Expr cond) {}

    /** List ({@code kind="list"}) or dict ({@code kind="dict"}, uses {@code key}) comprehension. */
    record Comp(String kind, Expr key, Expr elem, List<CompClause> clauses, int line) implements Expr {}

    record Const(Object value) implements Expr {}
    record Name(String id, int line) implements Expr {}
    record Bin(String op, Expr l, Expr r, int line) implements Expr {}
    record Un(String op, Expr e, int line) implements Expr {}
    record Logic(boolean and, Expr l, Expr r) implements Expr {}
    record Compare(Expr first, List<String> ops, List<Expr> rest, int line) implements Expr {}
    record Call(Expr fn, List<Expr> args, int line) implements Expr {}
    record Index(Expr target, Expr index, int line) implements Expr {}
    /** The {@code lo:hi:step} inside a subscript; omitted parts are null. */
    record Slice(Expr lo, Expr hi, Expr step) implements Expr {}
    record Attr(Expr target, String name, int line) implements Expr {}
    record ListLit(List<Expr> items) implements Expr {}
    record DictLit(List<Expr> keys, List<Expr> values) implements Expr {}
    record Tuple(List<Expr> items) implements Expr {}
    record IfExp(Expr cond, Expr a, Expr b) implements Expr {}
    record Lambda(List<String> params, Expr body) implements Expr {}
    record FString(List<Object> parts) implements Expr {} // String literals and Expr

    sealed interface Stmt permits ExprStmt, Assign, AugAssign, If, While, For, Def, Return, Break, Continue, Pass,
            Try, Raise, Assert, ContractStmt {}

    record ExprStmt(Expr e) implements Stmt {}
    record Assign(Expr target, Expr value, int line) implements Stmt {}
    record AugAssign(Expr target, String op, Expr value, int line) implements Stmt {}
    record If(Expr cond, List<Stmt> then, List<Stmt> orElse) implements Stmt {}
    /** A checked condition; {@code text} is its source rendering for error messages. */
    record Contract(Expr cond, String text, int line) {}
    /** Parse-time carrier for requires/ensures/invariant/decreases; extracted into Def/While/For before execution. */
    record ContractStmt(String kind, Contract contract) implements Stmt {}
    record While(Expr cond, List<Stmt> body, List<Contract> invariants, Contract decreases) implements Stmt {}
    record For(Expr target, Expr iter, List<Stmt> body, int line, List<Contract> invariants) implements Stmt {}
    record Def(String name, List<String> params, List<Expr> defaults, List<Stmt> body, List<Contract> requires,
               List<Contract> ensures, int line) implements Stmt {}
    record Return(Expr value) implements Stmt {}
    record Break() implements Stmt {}
    record Continue() implements Stmt {}
    record Pass() implements Stmt {}
    record Handler(List<String> types, String var, List<Stmt> body) {} // empty types = bare except
    record Try(List<Stmt> body, List<Handler> handlers, List<Stmt> orelse, List<Stmt> fin) implements Stmt {}
    record Assert(Expr cond, Expr msg, int line) implements Stmt {}
    record Raise(Expr value, int line) implements Stmt {}
}
