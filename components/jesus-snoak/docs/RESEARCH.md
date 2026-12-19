# Research directions

Jesus-Snoak is an early-stage software project, not a certified operational
platform. The topics below are research questions grounded in the current
implementation; they are not claims that the project already achieves a
particular result. A useful study should publish its workload, environment,
raw measurements, analysis scripts, and limitations.

## Snoak execution limits and resource use

`snoak/` implements a Python-syntax interpreter with configurable limits for
evaluated steps, call depth, wall time, output, and collection size
(`snoak/src/main/java/com/snoak/py/Limits.java`). One possible study is to
characterize how those limits affect completion rate, latency, CPU time, and
memory across representative and adversarial scripts. Compare policy settings
and report both rejected and completed workloads; the limits are not a formal
proof that every execution is safe.

## Bounded contract checking

`PythonEngine.verify` checks contract-bearing functions over bounded integer
inputs (`snoak/src/main/java/com/snoak/py/Verifier.java`). Studies could measure
how bound size and function arity affect coverage and runtime, or compare
reported outcomes with a curated set of known-correct and known-incorrect
examples. `HOLDS_WITHIN_BOUND` is limited to the tested inputs; it is not an
unbounded proof or a guarantee for other input types.

## Quartz worker isolation

The optional Quartz integration runs native integer-bytecode work in a
short-lived child JVM with a timeout and bounded output
(`snoak/src/main/java/com/snoak/py/QuartzEngine.java`). A controlled experiment
could compare failure containment and overhead with an in-process baseline.
This is process isolation, not an OS security boundary: the worker retains the
caller's identity and permissions, and Quartz is not a JVM bytecode
implementation or a class-file loader. Run only trusted bytecode where native
code is permitted.

## Watchdog recovery behavior

`jesus-system/` monitors configured processes and manages recovery actions.
A safe, synthetic fault-injection study could measure detection and recovery
latency, false positives, and behavior under repeated failures. Use isolated
test processes and document the recovery policy. The project is not certified
for operational deployment and must not be evaluated against live critical
infrastructure.

## Resilience controls around script execution

`ResilientPythonExecutor` combines a bulkhead, circuit breaker, and optional
retry. Retries default to zero because scripts may repeat host-function side
effects. A study could compare throughput, saturation behavior, and recovery
after injected infrastructure failures under documented concurrency levels;
report script errors separately from infrastructure failures.

## SPARK model boundary

`verification/ada-spark/` checks a separate model of selected execution-result
and recovery-report invariants. It does not prove the Java implementation
correct. Research could examine traceability between the model and Java
behavior, including which modeled properties are exercised by integration
tests and which remain assumptions.

## Citation and release records

The root `CITATION.cff` identifies this repository for citation. When citing a
particular release, use its archived release DOI if one is minted through
Zenodo; do not infer a DOI from the repository URL. Preserve the release tag,
source archive, benchmark inputs, and environment record alongside published
results.
