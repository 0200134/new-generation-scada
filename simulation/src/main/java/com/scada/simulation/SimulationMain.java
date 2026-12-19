package com.scada.simulation;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Locale;

public final class SimulationMain {
    private SimulationMain() {}

    public static void main(String[] args) throws Exception {
        if (args.length > 1) {
            throw new IllegalArgumentException("usage: SimulationMain [cycles]");
        }
        int cycles = args.length == 0 ? 1 : Integer.parseInt(args[0]);
        if (cycles < 1 || cycles > 100_000) {
            throw new IllegalArgumentException("cycles must be between 1 and 100000");
        }
        String policyPath = System.getProperty("scada.policy.path");
        if (policyPath == null || policyPath.isBlank()) {
            throw new IllegalArgumentException("scada.policy.path is required");
        }
        String auditPath = System.getProperty("scada.audit.path");
        if (auditPath == null || auditPath.isBlank()) {
            throw new IllegalArgumentException("scada.audit.path is required");
        }
        PolicyClient.Context approved = new PolicyClient.Context(true, true, true, true);
        long start = System.nanoTime();
        long totalRecoveryNanos = 0;
        long maxRecoveryNanos = 0;
        long maxSampledHeapBytes = 0;
        try (Simulation simulation = new Simulation(Path.of(policyPath), Path.of(auditPath))) {
            for (int i = 0; i < cycles; i++) {
                int value = i % 101;
                if (!simulation.runScript("setpoint = " + value, approved)
                        || simulation.snapshot().output() != value * 2) {
                    throw new IllegalStateException("simulation command failed at cycle " + i);
                }
                simulation.injectFault();
                long recoveryStart = System.nanoTime();
                for (int attempt = 0; attempt < 3; attempt++) {
                    simulation.poll();
                }
                VirtualPlant.Snapshot state = simulation.snapshot();
                if (!state.healthy() || state.output() != 0 || state.setpoint() != 0
                        || state.recoveries() != i + 1) {
                    throw new IllegalStateException("virtual recovery failed at cycle " + i);
                }
                long recoveryNanos = System.nanoTime() - recoveryStart;
                totalRecoveryNanos += recoveryNanos;
                maxRecoveryNanos = Math.max(maxRecoveryNanos, recoveryNanos);
                maxSampledHeapBytes = Math.max(maxSampledHeapBytes,
                        ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                simulation.poll();
            }
            double elapsedSeconds = (System.nanoTime() - start) / 1_000_000_000.0;
            System.out.printf(Locale.ROOT,
                    "Simulation completed: %d cycles; elapsed=%.3fs; recovery_avg=%.3fms; "
                            + "recovery_max=%.3fms; sampled_heap_max=%d bytes%n",
                    cycles, elapsedSeconds, totalRecoveryNanos / (cycles * 1_000_000.0),
                    maxRecoveryNanos / 1_000_000.0, maxSampledHeapBytes);
        }
    }
}
