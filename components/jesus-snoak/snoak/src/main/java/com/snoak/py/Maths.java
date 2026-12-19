package com.snoak.py;

import com.snoak.py.Interpreter.Builtin;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleUnaryOperator;

/** Pure numeric built-ins (a small {@code math} module): constants, elementary functions and integer helpers. */
final class Maths {
    private Maths() {}

    private static final int MAX_FACTORIAL = 20; // largest n whose factorial fits in a long

    static void install(Map<String, Object> g) {
        g.put("pi", Math.PI);
        g.put("tau", 2 * Math.PI);
        g.put("E", Math.E);
        g.put("inf", Double.POSITIVE_INFINITY);
        g.put("nan", Double.NaN);

        unary(g, "sqrt", StrictMath::sqrt, x -> x >= 0);
        unary(g, "exp", StrictMath::exp, x -> true);
        unary(g, "sin", StrictMath::sin, x -> !Double.isInfinite(x));
        unary(g, "cos", StrictMath::cos, x -> !Double.isInfinite(x));
        unary(g, "tan", StrictMath::tan, x -> !Double.isInfinite(x));
        unary(g, "asin", StrictMath::asin, x -> x >= -1 && x <= 1);
        unary(g, "acos", StrictMath::acos, x -> x >= -1 && x <= 1);
        unary(g, "atan", StrictMath::atan, x -> true);
        unary(g, "log2", x -> Double.isInfinite(x) ? x : Math.getExponent(x) >= Double.MIN_EXPONENT && x == Math.scalb(1.0, Math.getExponent(x))
                ? Math.getExponent(x) : StrictMath.log(x) / StrictMath.log(2), x -> x > 0);
        unary(g, "log10", StrictMath::log10, x -> x > 0);
        unary(g, "degrees", StrictMath::toDegrees, x -> true);
        unary(g, "radians", StrictMath::toRadians, x -> true);

        g.put("log", (Builtin) a -> {
            double x = num(a, 0, "log");
            if (!(x > 0)) throw domain();
            if (a.size() < 2) return StrictMath.log(x);
            double b = num(a, 1, "log");
            if (!(b > 0) || b == 1) throw domain();
            return StrictMath.log(x) / StrictMath.log(b);
        });
        g.put("atan2", (Builtin) a -> StrictMath.atan2(num(a, 0, "atan2"), num(a, 1, "atan2")));
        g.put("hypot", (Builtin) a -> StrictMath.hypot(num(a, 0, "hypot"), num(a, 1, "hypot")));
        g.put("floor", (Builtin) a -> toInt(Math.floor(num(a, 0, "floor"))));
        g.put("ceil", (Builtin) a -> toInt(Math.ceil(num(a, 0, "ceil"))));
        g.put("trunc", (Builtin) a -> { double x = num(a, 0, "trunc"); return toInt(x < 0 ? Math.ceil(x) : Math.floor(x)); });
        g.put("sign", (Builtin) a -> { double x = num(a, 0, "sign"); return x > 0 ? 1L : x < 0 ? -1L : 0L; });
        g.put("isnan", (Builtin) a -> Double.isNaN(num(a, 0, "isnan")));
        g.put("isinf", (Builtin) a -> Double.isInfinite(num(a, 0, "isinf")));
        g.put("clamp", (Builtin) a -> {
            double x = num(a, 0, "clamp"), lo = num(a, 1, "clamp"), hi = num(a, 2, "clamp");
            if (lo > hi) throw new PyException("ValueError", "clamp() lower bound exceeds upper bound");
            return a.stream().limit(3).allMatch(v -> v instanceof Long || v instanceof Boolean) ? (Object) (long) Math.max(lo, Math.min(hi, x)) : (Object) Math.max(lo, Math.min(hi, x));
        });

        g.put("gcd", (Builtin) a -> {
            try { return BigInteger.valueOf(Builtins.toLong(arg(a, 0, "gcd"))).gcd(BigInteger.valueOf(Builtins.toLong(arg(a, 1, "gcd")))).longValueExact(); }
            catch (ArithmeticException e) { throw new PyException("OverflowError", "integer overflow"); }
        });
        g.put("lcm", (Builtin) a -> {
            long x = Builtins.toLong(arg(a, 0, "lcm")), y = Builtins.toLong(arg(a, 1, "lcm"));
            if (x == 0 || y == 0) return 0L;
            try { return BigInteger.valueOf(x).multiply(BigInteger.valueOf(y)).abs().divide(BigInteger.valueOf(x).gcd(BigInteger.valueOf(y))).longValueExact(); }
            catch (ArithmeticException e) { throw new PyException("OverflowError", "integer overflow"); }
        });
        g.put("isqrt", (Builtin) a -> {
            long n = Builtins.toLong(arg(a, 0, "isqrt"));
            if (n < 0) throw domain();
            return BigInteger.valueOf(n).sqrt().longValueExact();
        });
        g.put("factorial", (Builtin) a -> {
            long n = Builtins.toLong(arg(a, 0, "factorial"));
            if (n < 0) throw new PyException("ValueError", "factorial() not defined for negative values");
            if (n > MAX_FACTORIAL) throw new PyException("OverflowError", "factorial() result exceeds 64 bits");
            long r = 1;
            for (long i = 2; i <= n; i++) r *= i;
            return r;
        });
        g.put("comb", (Builtin) a -> {
            long n = Builtins.toLong(arg(a, 0, "comb")), k = Builtins.toLong(arg(a, 1, "comb"));
            if (n < 0 || k < 0) throw new PyException("ValueError", "comb() arguments must be non-negative");
            if (k > n) return 0L;
            k = Math.min(k, n - k);
            BigInteger r = BigInteger.ONE;
            for (long i = 1; i <= k; i++) {
                r = r.multiply(BigInteger.valueOf(n - k + i)).divide(BigInteger.valueOf(i));
                if (r.bitLength() > 63) throw new PyException("OverflowError", "comb() result exceeds 64 bits");
            }
            return r.longValueExact();
        });
        g.put("powmod", (Builtin) a -> {
            long b = Builtins.toLong(arg(a, 0, "powmod")), x = Builtins.toLong(arg(a, 1, "powmod"));
            long m = Builtins.toLong(arg(a, 2, "powmod"));
            if (m <= 0) throw new PyException("ValueError", "powmod() modulus must be positive");
            if (x < 0) throw new PyException("ValueError", "powmod() exponent must be non-negative");
            return BigInteger.valueOf(b).modPow(BigInteger.valueOf(x), BigInteger.valueOf(m)).longValueExact();
        });
    }

    private static void unary(Map<String, Object> g, String name, DoubleUnaryOperator f, java.util.function.DoublePredicate ok) {
        g.put(name, (Builtin) a -> {
            double x = num(a, 0, name);
            if (!Double.isNaN(x) && !ok.test(x)) throw domain();
            return f.applyAsDouble(x);
        });
    }

    private static PyException domain() { return new PyException("ValueError", "math domain error"); }

    private static Object arg(List<Object> a, int i, String fn) {
        if (a.size() <= i) throw new PyException("TypeError", fn + "() missing required argument");
        return a.get(i);
    }

    private static double num(List<Object> a, int i, String fn) {
        Object v = arg(a, i, fn);
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        throw new PyException("TypeError", fn + "() argument must be a number, not '" + Interpreter.typeName(v) + "'");
    }

    /** {@code int(float)}: exact for every float in range; nan is a ValueError and inf or out-of-range an OverflowError. */
    static long floatToInt(double d) {
        if (Double.isNaN(d)) throw new PyException("ValueError", "cannot convert float NaN to integer");
        if (Double.isInfinite(d)) throw new PyException("OverflowError", "cannot convert float infinity to integer");
        if (d >= 0x1p63 || d < -0x1p63) throw new PyException("OverflowError", "int too large to convert");
        return (long) d;
    }

    private static long toInt(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d) || Math.abs(d) >= 9.0e18) throw new PyException("OverflowError", "cannot convert to integer");
        return (long) d;
    }
}
