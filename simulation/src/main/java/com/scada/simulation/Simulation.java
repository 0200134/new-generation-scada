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

final class Simulation implements AutoCloseable {
    private final VirtualPlant plant;
    private final PolicyClient policy;
    private final QuartzEngine quartz;
    private final PythonEngine snoak = new PythonEngine();
    private final WatchdogAgent watchdog;

    Simulation(Path policyExecutable) throws IOException {
        quartz = QuartzEngine.load();
        policy = new PolicyClient(policyExecutable);
        plant = new VirtualPlant();
        WatchdogProperties properties = new WatchdogProperties();
        properties.setHealthEndpoint(plant.healthEndpoint());
        properties.setHttpTimeout(Duration.ofSeconds(2));
        properties.setFailureThreshold(3);
        watchdog = new WatchdogAgent(properties, new HttpVitalsProbe(properties),
                new VitalsRegistry(), new VirtualRecovery(properties, plant));
    }

    boolean runScript(String script, PolicyClient.Context context) throws IOException, InterruptedException {
        if (!plant.snapshot().healthy()) {
            throw new IllegalStateException("virtual plant is faulted");
        }
        Object result = snoak.run(script).globals().get("setpoint");
        if (!(result instanceof Long number)) {
            throw new IllegalArgumentException("script must set an integer setpoint");
        }
        int value = Math.toIntExact(number);
        if (!policy.permits(value, context)) {
            return false;
        }
        if (value < 0 || value > 100) {
            throw new IllegalStateException("policy permitted an invalid simulation setpoint");
        }
        QuartzEngine.Result calculated = quartz.execute(new byte[] {
                0x10, (byte) value, 0x05, 0x68, (byte) 0xac
        });
        if (calculated.status() != QuartzEngine.Status.SUCCESS) {
            throw new IllegalStateException("Quartz execution failed: " + calculated.status());
        }
        plant.apply(value, calculated.value());
        return true;
    }

    VirtualPlant.Snapshot snapshot() {
        return plant.snapshot();
    }

    void injectFault() {
        plant.fault();
    }

    void poll() {
        watchdog.monitorAndHeal();
    }

    @Override
    public void close() {
        plant.close();
    }

    private static final class VirtualRecovery extends ProcessLifecycleManager {
        private final VirtualPlant plant;

        VirtualRecovery(WatchdogProperties properties, VirtualPlant plant) {
            super(properties);
            this.plant = plant;
        }

        @Override
        public EjectionReport ejectAndResurrect(String reason) {
            plant.recover();
            return new EjectionReport(reason, 0, true, Instant.now());
        }
    }
}
