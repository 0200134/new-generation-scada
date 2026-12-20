package com.scada.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SimulationTest {
    @TempDir Path tempDir;
    private static final PolicyClient.Context APPROVED =
            new PolicyClient.Context(true, true, true, true);

    private Path policyPath() {
        return Path.of(System.getProperty("scada.policy.path"));
    }

    @Test
    void snoakPolicyAndQuartzDriveOnlyPermittedVirtualSetpoints() throws Exception {
        try (Simulation simulation = new Simulation(policyPath(), tempDir.resolve("audit.log"))) {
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
        try (Simulation simulation = new Simulation(policyPath(), tempDir.resolve("audit.log"))) {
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
        try (Simulation simulation = new Simulation(Path.of("missing-policy-executable"), tempDir.resolve("audit.log"))) {
            assertThrows(IOException.class, () -> simulation.runScript("setpoint = 10", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(true, 0, 0, 0), simulation.snapshot());
        }
    }

    @Test
    void auditRecordsPersistAcrossSimulationRestarts() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (Simulation simulation = new Simulation(policyPath(), log)) {
            assertTrue(simulation.runScript("setpoint = 12", APPROVED));
            assertThrows(IllegalArgumentException.class, () -> simulation.runScript("setpoint = 'secret'", APPROVED));
            simulation.injectFault();
            simulation.poll();
            simulation.poll();
            simulation.poll();
        }
        String first = Files.readString(log);
        assertTrue(first.contains("COMMAND_APPLIED\n"));
        assertTrue(first.contains("COMMAND_FAILED_RUNTIME\n"));
        assertTrue(first.contains("RECOVERY_COMPLETED\n"));
        assertFalse(first.contains("secret"));
        try (Simulation simulation = new Simulation(policyPath(), log)) {
            assertFalse(simulation.runScript("setpoint = 101", APPROVED));
        }
        String second = Files.readString(log);
        assertTrue(second.startsWith(first));
        assertTrue(second.contains("COMMAND_REJECTED\n"));
    }

    @Test
    void failedRecoveryCheckLeavesPlantFaultedAndIsRecorded() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (Simulation simulation = new Simulation(Path.of("missing-policy-executable"), log)) {
            simulation.injectFault();
            simulation.poll();
            simulation.poll();
            assertThrows(IOException.class, simulation::poll);
            assertEquals(new VirtualPlant.Snapshot(false, 0, 0, 0), simulation.snapshot());
        }
        assertTrue(Files.readString(log).contains("RECOVERY_FAILED_IO\n"));
    }

    @Test
    void recoveryRejectsPolicyThatPermitsUnauthorizedCommands() throws Exception {
        PolicyClient policy = mock(PolicyClient.class);
        when(policy.permits(eq(0), any())).thenReturn(true);
        Path log = tempDir.resolve("audit.log");
        try (Simulation simulation = new Simulation(policy, new AuditLog(log))) {
            simulation.injectFault();
            simulation.poll();
            simulation.poll();
            assertThrows(IllegalStateException.class, simulation::poll);
            assertEquals(new VirtualPlant.Snapshot(false, 0, 0, 0), simulation.snapshot());
        }
        assertTrue(Files.readString(log).contains("RECOVERY_FAILED_RUNTIME\n"));
    }

    @Test
    void failedAuditAfterApplyFaultsPlantAndBlocksFurtherCommands() throws Exception {
        Path log = tempDir.resolve("audit.log");
        AuditLog audit = spy(new AuditLog(log));
        doThrow(new IOException("disk failure")).when(audit).record(eq("COMMAND_APPLIED"), any());
        try (Simulation simulation = new Simulation(policyPath(), audit)) {
            assertThrows(IOException.class, () -> simulation.runScript("setpoint = 12", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(false, 0, 0, 0), simulation.snapshot());
            assertThrows(IOException.class, () -> simulation.runScript("setpoint = 13", APPROVED));
            assertThrows(IOException.class, simulation::poll);
        }
        assertThrows(IOException.class, () -> new AuditLog(log));
    }

    @Test
    void unexpectedAuditFailureAlsoFaultsPlant() throws Exception {
        AuditLog audit = spy(new AuditLog(tempDir.resolve("audit.log")));
        doThrow(new IllegalStateException("audit failed")).when(audit).record(eq("COMMAND_APPLIED"), any());
        try (Simulation simulation = new Simulation(policyPath(), audit)) {
            assertThrows(IllegalStateException.class, () -> simulation.runScript("setpoint = 12", APPROVED));
            assertEquals(new VirtualPlant.Snapshot(false, 0, 0, 0), simulation.snapshot());
            assertThrows(IOException.class, () -> simulation.runScript("setpoint = 13", APPROVED));
        }
    }

    @Test
    void refusesConcurrentOrIncompleteAuditLog() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (AuditLog ignored = new AuditLog(log)) {
            assertThrows(IOException.class, () -> new AuditLog(log));
        }
        Files.writeString(log, "incomplete");
        assertThrows(IOException.class, () -> new AuditLog(log));
    }

    @Test
    void unresolvedStartedOperationPreventsRestart() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (AuditLog audit = new AuditLog(log)) {
            audit.record("COMMAND_STARTED", java.util.UUID.randomUUID());
        }
        IOException error = assertThrows(IOException.class, () -> new AuditLog(log));
        assertTrue(error.getMessage().contains("unresolved"));
    }

    @Test
    void modifiedAuditLogFaultsVirtualPlantAndBlocksRecovery() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (Simulation simulation = new Simulation(policyPath(), log)) {
            assertTrue(simulation.runScript("setpoint = 12", APPROVED));
            byte[] bytes = Files.readAllBytes(log);
            bytes[0] = bytes[0] == '1' ? (byte) '2' : (byte) '1';
            Files.write(log, bytes);
            assertThrows(IOException.class, simulation::poll);
            assertEquals(new VirtualPlant.Snapshot(false, 0, 0, 0), simulation.snapshot());
            assertThrows(IOException.class, () -> simulation.runScript("setpoint = 13", APPROVED));
            assertThrows(IOException.class, simulation::poll);
        }
    }
}
