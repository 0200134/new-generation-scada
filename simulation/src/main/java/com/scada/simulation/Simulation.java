package com.scada.simulation;

import com.jesus.system.config.WatchdogProperties;
import com.jesus.system.core.ProcessLifecycleManager;
import com.jesus.system.core.VitalsRegistry;
import com.jesus.system.monitor.HttpVitalsProbe;
import com.jesus.system.monitor.WatchdogAgent;
import com.snoak.py.PythonEngine;
import com.snoak.py.QuartzEngine;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

final class Simulation implements AutoCloseable {
    private final VirtualPlant plant;
    private final PolicyClient policy;
    private final QuartzEngine quartz;
    private final PythonEngine snoak = new PythonEngine();
    private final WatchdogAgent watchdog;
    private final VirtualRecovery recovery;
    private final AuditLog audit;
    private boolean auditFailed;

    Simulation(Path policyExecutable, Path auditPath) throws IOException {
        this(policyExecutable, new AuditLog(auditPath));
    }

    Simulation(Path policyExecutable, AuditLog audit) throws IOException {
        this(new PolicyClient(policyExecutable), audit);
    }

    Simulation(PolicyClient policy, AuditLog audit) throws IOException {
        this.audit = audit;
        try {
            quartz = QuartzEngine.load();
            this.policy = policy;
            plant = new VirtualPlant();
        } catch (IOException | RuntimeException | Error e) {
            try { audit.close(); } catch (IOException closeFailure) { e.addSuppressed(closeFailure); }
            throw e;
        }
        WatchdogProperties properties = new WatchdogProperties();
        properties.setHealthEndpoint(plant.healthEndpoint());
        properties.setHttpTimeout(Duration.ofSeconds(2));
        properties.setFailureThreshold(3);
        recovery = new VirtualRecovery(properties);
        watchdog = new WatchdogAgent(properties, new HttpVitalsProbe(properties),
                new VitalsRegistry(), recovery);
    }

    synchronized boolean runScript(String script, PolicyClient.Context context) throws IOException, InterruptedException {
        UUID id = UUID.randomUUID();
        try {
            record("COMMAND_STARTED", id);
            if (!plant.snapshot().healthy()) {
                throw new IllegalStateException("virtual plant is faulted");
            }
            Object result = snoak.run(script).globals().get("setpoint");
            if (!(result instanceof Long number)) {
                throw new IllegalArgumentException("script must set an integer setpoint");
            }
            int value = Math.toIntExact(number);
            if (!policy.permits(value, context)) {
                record("COMMAND_REJECTED", id);
                return false;
            }
            if (value < 0 || value > 100) {
                throw new IllegalStateException("policy permitted an invalid simulation setpoint");
            }
            QuartzEngine.Result calculated = calculate(value);
            if (calculated.status() != QuartzEngine.Status.SUCCESS || calculated.value() != value * 2) {
                throw new IllegalStateException("Quartz returned unexpected result: " + calculated);
            }
            record("COMMAND_APPROVED", id);
            synchronized (plant) {
                plant.apply(value, calculated.value());
                record("COMMAND_APPLIED", id);
            }
            return true;
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            recordFailure("COMMAND_FAILED", id, e);
            throw e;
        }
    }

    private QuartzEngine.Result calculate(int value) {
        return quartz.execute(new byte[] {0x10, (byte) value, 0x05, 0x68, (byte) 0xac});
    }

    private void record(String event, UUID id) throws IOException {
        if (auditFailed) throw new IOException("audit log is unavailable");
        try {
            audit.record(event, id);
        } catch (IOException | RuntimeException | Error e) {
            auditFailed = true;
            plant.fault();
            throw e;
        }
    }

    private void recordFailure(String event, UUID id, Throwable failure) {
        try {
            String category = failure instanceof InterruptedException ? "INTERRUPTED"
                    : failure instanceof IOException ? "IO"
                    : failure instanceof Error ? "ERROR" : "RUNTIME";
            record(event + "_" + category, id);
        } catch (IOException | RuntimeException auditError) {
            if (auditError != failure) failure.addSuppressed(auditError);
        } catch (Error auditError) {
            if (auditError != failure) auditError.addSuppressed(failure);
            throw auditError;
        }
    }

    synchronized VirtualPlant.Snapshot snapshot() {
        return plant.snapshot();
    }

    synchronized void injectFault() throws IOException {
        plant.fault();
        record("FAULT_INJECTED", UUID.randomUUID());
    }

    synchronized void poll() throws IOException, InterruptedException {
        if (auditFailed) throw new IOException("audit log is unavailable");
        try {
            audit.verifyUnchanged();
        } catch (IOException | RuntimeException | Error e) {
            auditFailed = true;
            plant.fault();
            throw e;
        }
        watchdog.monitorAndHeal();
        Throwable failure = recovery.takeFailure();
        if (failure instanceof IOException e) throw e;
        if (failure instanceof InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
        if (failure instanceof RuntimeException e) throw e;
    }

    @Override
    public synchronized void close() throws IOException {
        try (audit) {
            plant.close();
        }
    }

    private final class VirtualRecovery extends ProcessLifecycleManager {
        private Throwable failure;

        VirtualRecovery(WatchdogProperties properties) {
            super(properties);
        }

        Throwable takeFailure() {
            Throwable result = failure;
            failure = null;
            return result;
        }

        @Override
        public EjectionReport ejectAndResurrect(String reason) {
            UUID id = UUID.randomUUID();
            try {
                record("RECOVERY_STARTED", id);
                VirtualPlant.Snapshot state = plant.snapshot();
                if (state.healthy() || state.setpoint() != 0 || state.output() != 0) {
                    throw new IllegalStateException("virtual plant failed recovery state check");
                }
                if (!policy.permits(0, new PolicyClient.Context(true, true, true, true))
                        || policy.permits(0, new PolicyClient.Context(false, true, true, true))) {
                    throw new IllegalStateException("policy recovery self-check failed");
                }
                QuartzEngine.Result check = calculate(1);
                if (check.status() != QuartzEngine.Status.SUCCESS || check.value() != 2) {
                    throw new IllegalStateException("Quartz recovery self-check failed");
                }
                record("RECOVERY_APPROVED", id);
                synchronized (plant) {
                    plant.recover();
                    record("RECOVERY_COMPLETED", id);
                }
                return new EjectionReport(reason, 0, true, Instant.now());
            } catch (IOException | InterruptedException | RuntimeException e) {
                plant.fault();
                recordFailure("RECOVERY_FAILED", id, e);
                failure = e;
                return new EjectionReport(reason, 0, false, Instant.now());
            } catch (Error e) {
                plant.fault();
                recordFailure("RECOVERY_FAILED", id, e);
                throw e;
            }
        }
    }
}
