package com.snoak.py;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Repeatable micro-benchmark: {@code java -cp snoak.jar com.snoak.py.Benchmark [iterations]}.
 * Reports wall time, process CPU time (a proxy for energy: CPU-seconds per workload), GC and heap.
 * Real energy needs an external meter (e.g. RAPL or a power meter) over the same workload.
 */
public final class Benchmark {
    private Benchmark() {}

    static final Map<String, String> WORKLOADS = new LinkedHashMap<>();
    static {
        WORKLOADS.put("loop", "t = 0\nfor i in range(20000):\n    t += i % 7\nprint(t)");
        WORKLOADS.put("fib", "def fib(n):\n    return n if n < 2 else fib(n-1) + fib(n-2)\nprint(fib(18))");
        WORKLOADS.put("collections", "l = [i * i for i in range(2000)]\nd = {}\nfor x in l:\n    d[x] = x + 1\nprint(len(d), sum(l))");
        WORKLOADS.put("strings", "s = ''\nfor i in range(500):\n    s += str(i)\nprint(len(s), s.upper()[:5])");
        WORKLOADS.put("math", "t = 0.0\nfor i in range(1, 3000):\n    t += sqrt(i) + log(i) + sin(i)\nprint(round(t, 3))");
    }

    public static void main(String[] args) {
        int iterations = args.length > 0 ? Math.max(1, Integer.parseInt(args[0])) : 200;
        PythonEngine engine = new PythonEngine(Limits.defaults());
        System.out.printf(Locale.ROOT, "snoak benchmark | java %s | %s %s | cpus=%d | iterations=%d%n",
                System.getProperty("java.version"), System.getProperty("os.name"), System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(), iterations);
        System.out.printf(Locale.ROOT, "%-12s %10s %10s %12s %10s %8s%n", "workload", "runs/s", "ms/run", "cpu-ms/run", "gc-ms", "ok");
        for (Map.Entry<String, String> w : WORKLOADS.entrySet()) {
            for (int i = 0; i < Math.min(20, iterations); i++) engine.runSafe(w.getValue(), Map.of()); // warm-up
            long gc0 = gcMillis();
            long cpu0 = cpuNanos();
            long t0 = System.nanoTime();
            int ok = 0;
            for (int i = 0; i < iterations; i++) if (engine.runSafe(w.getValue(), Map.of()).ok()) ok++;
            double wallMs = (System.nanoTime() - t0) / 1e6;
            double cpuMs = (cpuNanos() - cpu0) / 1e6;
            System.out.printf(Locale.ROOT, "%-12s %10.1f %10.3f %12.3f %10d %5d/%d%n", w.getKey(),
                    iterations / (wallMs / 1000.0), wallMs / iterations, cpuMs / iterations, gcMillis() - gc0, ok, iterations);
        }
        Runtime rt = Runtime.getRuntime();
        System.out.printf(Locale.ROOT, "heap used=%d MiB max=%d MiB%n",
                (rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20);
    }

    private static long cpuNanos() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getProcessCpuTime();
        }
        return -1;
    }

    private static long gcMillis() {
        long t = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) t += Math.max(0, b.getCollectionTime());
        return t;
    }
}
