package com.snoak.py;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Guest-visible semantics and sandbox bounds found by review; each case failed before its fix. */
class InterpreterRegressionTest {
    private final PythonEngine engine = new PythonEngine(Limits.defaults().withMaxMillis(3000));

    private String out(String src) { return engine.run(src).output(); }

    private String kind(String src) { return engine.runSafe(src, Map.of()).errorKind(); }

    private static long engineThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.isAlive() && t.getName().equals("pyengine")).count();
    }

    @Test
    void structuralWorkOnAliasedValuesIsChargedAndTheWorkerStops() throws Exception {
        long before = engineThreads();
        String build = "x = [0]\ny = [0]\nfor i in range(60):\n    x = [x, x]\n    y = [y, y]\n";
        for (String op : new String[] {"print(x == y)", "print(x < y)", "s = str(x)", "print(x in [y])"}) {
            long t0 = System.nanoTime();
            assertEquals("LimitError", kind(build + op), op);
            assertTrue(System.nanoTime() - t0 < 5_000_000_000L, op + " was not stopped promptly");
        }
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (engineThreads() > before && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(engineThreads() <= before, "a script thread kept running after its run ended");

        // Hashing and old_ snapshots visit each shared node once, so these stay linear and simply succeed.
        // (Built inside functions: as globals these values would be too large to return, see below.)
        assertEquals("1\n", out("def h():\n    t = (0,)\n    for i in range(60):\n        t = (t, t)\n    d = {t: 1}\n    return d[t]\nprint(h())"));
        assertEquals("ok\n", out("def f(v):\n    ensures len(v) == len(old_v)\n    return v\ndef g():\n    x = [0]\n"
                + "    for i in range(60):\n        x = [x, x]\n    f(x)\ng()\nprint('ok')"));
        // Returned globals are counted as a JSON writer would expand them.
        assertEquals("LimitError", kind("x = [0]\nfor i in range(60):\n    x = [x, x]"));
        assertEquals("LimitError", kind("b = 'x' * 1000000\nl = [b] * 100"));
        assertEquals("ok\n", engine.runSafe("b = 'x' * 1000000\nl = [b] * 5\nprint('ok')", Map.of()).output());
        assertEquals("[1, [...]]\n", out("a = [1]\na.append(a)\nprint(a)"));
    }

    @Test
    void caseMappingIsLinearAndSizeChecked() {
        long t0 = System.nanoTime();
        assertEquals("2000000 2000000 1000001\n", out("b = 'ß' * 1000000\nprint(len(b.upper()), len(('İ' * 1000000).lower()), len(b.capitalize()))"));
        assertTrue(System.nanoTime() - t0 < 3_000_000_000L, "case mapping is not linear");
        assertEquals("LimitError", kind("s = ('ﬃ' * 4000000).upper()"));
        assertEquals("STRASSE σς\n", out("print('straße'.upper(), 'ΣΣ'.lower())"));
    }

    @Test
    void sortingMixedIntsAndFloatsIsConsistent() {
        String src = "a = 9007199254740992\nb = 9007199254740993\nc = 9007199254740992.0\nl = []\nseed = 7\n"
                + "for i in range(300):\n    seed = (seed * 1103515245 + 12345) % 2147483648\n    l.append([a, b, c][seed % 3])\n"
                + "l.sort()\nok = True\nfor i in range(len(l) - 1):\n    if l[i] > l[i + 1]:\n        ok = False\nprint(ok, b > c, b == c, a == c)";
        assertEquals("True True False True\n", out(src));
        assertEquals("[0.5, 1, nan]\n", out("l = [nan, 1, 0.5]\nl.sort()\nprint(l)"));
        assertEquals("False False False True\n", out("print(1 < nan, nan > 1, nan == nan, nan != nan)"));
    }

    @Test
    void stringBuildersRespectTheCollectionLimit() {
        String b = "b = 'x' * 10000000\n";
        assertEquals("LimitError", kind(b + "s = ('%s' * 20) % tuple([b] * 20)"));
        assertEquals("LimitError", kind(b + "s = str([b] * 20)"));
        assertEquals("LimitError", kind(b + "s = f'{b}{b}{b}'"));
        assertEquals("LimitError", kind(b + "s = ('{}' * 20).format(*[b] * 20)".replace("*[b] * 20", "b, b, b, b, b, b, b, b, b, b, b, b, b, b, b, b, b, b, b, b")));
        assertEquals("LimitError", kind(b + "print(b, b)"));
    }

    @Test
    void conversionsAndArithmeticRaiseInsteadOfWrapping() {
        assertEquals("ValueError", kind("int(nan)"));
        assertEquals("OverflowError", kind("int(inf)"));
        assertEquals("OverflowError", kind("int(1e300)"));
        assertEquals("OverflowError", kind("round(1e300)"));
        assertEquals("ValueError", kind("round(nan)"));
        assertEquals("3 -3 9007199254740992\n", out("print(int(3.9), int(-3.9), int(2.0 ** 53))"));
        assertEquals("ZeroDivisionError", kind("0 ** -1"));
        assertEquals("ZeroDivisionError", kind("0.0 ** -1"));
        assertEquals("OverflowError", kind("enumerate([1, 2], 9223372036854775807)"));
        assertEquals("[(9223372036854775807, 1)]\n", out("print(enumerate([1], 9223372036854775807))"));
        assertEquals("-1 1 1\n", out("print(-True, +True, abs(True))"));
    }

    @Test
    void equalityAndKeysFollowPythonAcrossNumericTypes() {
        assertEquals("True True True True False\n", out("print([1] == [1.0], {1: 1} == {1: 1.0}, [True] == [1], (1,) in [(1.0,)], [1, 2] == (1, 2))"));
        assertEquals("a\n", out("print({(1,): 'a'}[(1.0,)])"));
        assertEquals("True True a\n", out("print(1.0 in {1: 'a'}, True in {1: 'a'}, {1: 'a'}.get(1.0))"));
        assertEquals("TypeError", kind("[] in {}"));
        assertEquals("TypeError", kind("d = {([1], 2): 3}"));
        assertEquals("2 False\n", out("d = {1e19: 1, 1e20: 2}\nprint(len(d), 9223372036854775807 in d)"));
    }

    @Test
    void stringsIndexByCodePoint() {
        assertEquals("2 a True 1 a😀 3 -😀- a\n", out(
                "s = '😀a'\nprint(len(s), s[1], s[0] == '😀', s.find('a'), s[::-1], s.count(''), '😀'.replace('', '-'), s[-1])"));
        assertEquals("['\\uffff', '😀']\n".replace("\\uffff", "\uffff"), out("print(sorted(['😀', '\uffff']))"));
        assertEquals("True\n", out("s = 'x😀y'\nprint([s[i] for i in range(len(s))] == list(s))"));
    }

    @Test
    void statementsBehaveLikePython() {
        assertEquals("[1, 2]\n", out("a = [1]\nb = a\na += [2]\nprint(b)"));
        assertEquals("[1] {0: 1}\n", out("n = [0]\ndef g():\n    n[0] += 1\n    return 0\nd = {0: 0}\nd[g()] += 1\nprint(n, d)"));
        assertEquals("ok\n", out("try:\n    raise ValueError\nexcept ValueError as e:\n    print('ok')"));
        assertEquals("None {'a': None} {'k': None}\n", out("d = {'a': None}\nv = d.setdefault('a', 5)\ne = {}\ne.setdefault('k')\nprint(v, d, e)"));
        assertEquals("{1: 2, 3: 4}\n", out("d = {}\nd.update([(1, 2)])\nd.update({3: 4})\nprint(d)"));
        assertEquals("TypeError", kind("d = {}\nd.update(5)"));
        assertEquals("SyntaxError", kind("print('a')\nreturn\nprint('b')"));
        assertEquals("SyntaxError", kind("def f():\n    break\n    return 1"));
        assertEquals("SyntaxError", kind("if True:\n    continue"));
        assertEquals("SyntaxError", kind("for i in range(3):\n    def g():\n        break"));
        assertEquals("0\n1\n", out("for i in range(5):\n    if i == 2:\n        break\n    print(i)"));
    }
}
