package com.snoak.py;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Cross-feature scenarios: each test combines several language features the way a real script would. */
class IntegrationTest {
    private final PythonEngine engine = new PythonEngine(Limits.defaults().withMaxMillis(3000));

    @Test
    void fixedPointLedgerWithContractsLifetimesAndErrorHandling() {
        String src = """
def transfer<'a>(acct: &'a mut dict, amount: float) -> &'a dict:
    requires amount > 0
    ensures result["balance"] == old_acct["balance"] - amount
    if acct["balance"] < amount:
        raise ValueError("insufficient")
    acct["balance"] = acct["balance"] - amount
    return acct

acct = {"balance": 10.10}
transfer(acct, 0.10)
print(acct["balance"])
try:
    transfer(acct, 100.0)
except ValueError as e:
    print("rejected", e)
try:
    transfer(acct, -1.0)
except PreconditionError:
    print("precondition")
print(acct["balance"])
""";
        assertEquals("10.0\nrejected insufficient\nprecondition\n10.0\n", engine.run(src).output());
    }

    @Test
    void verifiedRunRefusesBrokenContractsAndRunsGoodOnes() {
        String good = "def inc(x):\n    requires x >= 0\n    ensures result == x + 1\n    return x + 1\nprint(inc(2))\n";
        String bad = "def inc(x):\n    requires x >= 0\n    ensures result == x + 2\n    return x + 1\nprint(inc(2))\n";
        assertEquals("3\n", engine.runVerified(good, Map.of()).output());
        PyException e = assertThrows(PyException.class, () -> engine.runVerified(bad, Map.of()));
        assertEquals("VerificationError", e.kind());
        List<Verifier.Verification> v = engine.verify(good);
        assertEquals(Verifier.Status.HOLDS_WITHIN_BOUND, v.get(0).status());
    }

    @Test
    void runSafeKeepsPartialOutputAndNeverThrowsForEveryFailureKind() {
        String[][] cases = {
            {"print('a')\n1 / 0", "ZeroDivisionError"},
            {"print('a')\nx = [][3]", "IndexError"},
            {"print('a')\nundefined_name", "NameError"},
            {"print('a')\nnet.get('https://example.com')", "NameError"}, // net is not even defined unless enabled
            {"print('a')\ndef f(:\n", "SyntaxError"},
        };
        for (String[] c : cases) {
            PythonEngine.Outcome o = engine.runSafe(c[0], null);
            assertFalse(o.ok(), c[0]);
            assertEquals(c[1], o.errorKind(), c[0]);
        }
        PythonEngine.Outcome loop = new PythonEngine(Limits.defaults().withMaxMillis(200)).runSafe("while True:\n    pass", null);
        assertFalse(loop.ok());
        assertEquals("LimitError", loop.errorKind());
    }

    @Test
    void limitErrorsCannotBeSwallowedByScripts() {
        PythonEngine small = new PythonEngine(Limits.defaults().withMaxMillis(300));
        PythonEngine.Outcome o = small.runSafe("""
try:
    while True:
        pass
except Exception:
    print("swallowed")
""", null);
        assertFalse(o.ok());
        assertFalse(o.output().contains("swallowed"));
    }

    @Test
    void channelsPipeBetweenBlocksWithoutAnyNetworkAccess() {
        PythonEngine e = new PythonEngine(Limits.defaults()).withNet(NetPolicy.channelsOnly());
        String src = """
raw = net.channel("raw")
clean = net.channel("clean")
raw.send(1).send(2).send(3)
raw.pipe(clean)
total = 0
for v in clean.drain():
    total = total + v
print(total)
try:
    net.get("https://example.com")
except NetworkError:
    print("blocked")
""";
        assertEquals("6\nblocked\n", e.run(src).output());
    }

    @Test
    void hostFunctionsFailuresAreContainedAndHostVariablesAreVisible() {
        PythonEngine e = new PythonEngine(Limits.defaults())
            .register("boom", a -> { throw new IllegalStateException("secret-host-detail"); })
            .register("twice", a -> ((Long) a[0]) * 2);
        PythonEngine.Outcome o = e.runSafe("print(twice(n))\nboom()", Map.of("n", 21L));
        assertEquals("42\n", o.output());
        assertFalse(o.ok());
        assertFalse(String.valueOf(o.errorMessage()).contains("secret-host-detail"));
    }

    @Test
    void resilientExecutorReportsFailuresAsOutcomesAndKeepsServing() {
        ResilientPythonExecutor ex = new ResilientPythonExecutor(engine, ResilientPythonExecutor.Config.defaults());
        for (int i = 0; i < 5; i++) {
            assertFalse(ex.runSafe("1 / 0", Map.of()).ok());
        }
        // script-level failures must not poison the executor for later healthy calls
        PythonEngine.Outcome ok = ex.runSafe("print(1 + 1)", Map.of());
        assertTrue(ok.ok(), String.valueOf(ok.errorMessage()));
        assertEquals("2\n", ok.output());
    }

    @Test
    void hostileInputsAreRejectedCleanly() {
        String deep = "(".repeat(5000) + "1" + ")".repeat(5000);
        PythonEngine.Outcome nested = engine.runSafe(deep, null);
        assertFalse(nested.ok());
        assertEquals("SyntaxError", nested.errorKind());
        PythonEngine.Outcome big = engine.runSafe("x = [0] * 100000000000", null);
        assertFalse(big.ok());
    }
}
