# Reproducible benchmark runs

The current benchmark harness measures Snoak interpreter workloads only. It is
a microbenchmark, not a platform-wide comparison or an energy measurement.
GitHub Actions runs it as a smoke test; those results are not a stable
performance baseline.

## Requirements and run

Use JDK 21 and Maven. From the repository root, run:

```sh
sh snoak/scripts/run-benchmark.sh 200
```

The argument is the number of measured runs per workload (default: `200`).
The harness builds the Snoak module, records the UTC date, Git revision,
operating-system details, Java version, and Maven version, then runs the
benchmark in a fresh JVM. Capture the complete report if you want to retain or
share it:

```sh
sh snoak/scripts/run-benchmark.sh 200 > benchmark-results.txt 2>&1
```

The benchmark warms each workload up to 20 times, then reports runs/second,
wall-clock milliseconds/run, process CPU milliseconds/run when supported by
the JVM, GC time, success count, and heap use. Workloads cover loops,
recursion, collections, strings, and math. The JVM reports its OS,
architecture, and available processor count.

## Reporting results

For comparisons, run at least five independent invocations on an otherwise
idle machine and retain every report. Record the CPU model, installed memory,
JDK vendor/build, Maven version, JVM options, power mode, and any relevant
virtualization or container limits; the harness cannot reliably discover all
of these across operating systems. Do not compare a single GitHub-hosted CI
measurement with a local run as if they were controlled trials.

Keep the source revision, workload iteration count, raw output, and any
analysis code with the reported summary. Report the distribution across runs
(for example, median and range), not just the fastest result. Do not treat
process CPU time as energy: it is an approximate CPU-usage measure, and
energy comparisons require a separately documented meter and measurement
procedure.
