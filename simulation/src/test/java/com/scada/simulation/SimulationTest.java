package com.scada.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SimulationTest {
    private static final PolicyClient.Context APPROVED =
            new PolicyClient.Context(true, true, true, true);

    private Path policyPath() {
        return Path.of(System.getProperty("scada.policy.path"));
    }

    @Test
    void snoakPolicyAndQuartzDriveOnlyPermittedVirtualSetpoints() throws Exception {
        try (Simulation simulation = new Simulation(policyPath())) {
            assertTrue(simulation.runScript("setpoint = 20 + 1", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(true, 21, 42, 0), simulation.snapshot());
            assertFalse(simulation.runScript("setpoint = 22",
                    new PolicyClient.Context(true, true, true, false)));
            assertFalse(simulation.runScript("setpoint = 22",
                    new PolicyClient.Context(true, false, true, true)));
            assertFalse(simulation.runScript("setpoint = 22",
                    new PolicyClient.Context(true, true, false, true)));
            assertFalse(simulation.runScript("setpoint = 101", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(true, 21, 42, 0), simulation.snapshot());
            assertThrows(IllegalArgumentException.class, () -> simulation.runScript("setpoint = 'bad'", APPROVED));
        }
    }

    @Test
    void watchdogRestoresFaultedPlantToSafeStateAfterThreshold() throws Exception {
        try (Simulation simulation = new Simulation(policyPath())) {
            assertTrue(simulation.runScript("setpoint = 7", APPROVED));
            simulation.injectFault();
            assertThrows(IllegalStateException.class, () -> simulation.runScript("setpoint = 8", APPROVED));
            simulation.poll();
            simulation.poll();
            assertEquals(new VirtualPlant.Snapshot(false, 0, 0, 0), simulation.snapshot());
            simulation.poll();
            assertEquals(new VirtualPlant.Snapshot(true, 0, 0, 1), simulation.snapshot());
            simulation.poll();
            assertTrue(simulation.runScript("setpoint = 8", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(true, 8, 16, 1), simulation.snapshot());
        }
    }

    @Test
    void unavailablePolicyFailsWithoutChangingThePlant() throws Exception {
        try (Simulation simulation = new Simulation(Path.of("missing-policy-executable"))) {
            assertThrows(IOException.class, () -> simulation.runScript("setpoint = 10", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(true, 0, 0, 0), simulation.snapshot());
        }
    }
}
