package com.jesus.system.core;

import com.jesus.system.config.WatchdogProperties;
import com.snoak.py.PyException;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WatchdogPythonFunctionsTest {
    private final WatchdogProperties properties = new WatchdogProperties();
    private final ProcessLifecycleManager lifecycleManager = mock(ProcessLifecycleManager.class);
    private final VitalsRegistry vitals = new VitalsRegistry();
    private final WatchdogPythonFunctions functions =
            new WatchdogPythonFunctions(properties, lifecycleManager, vitals);

    @Test
    void reportsLatestVitalsToSnoakScripts() {
        vitals.reportUp("actuator-ping", "healthy");

        var status = functions.status();

        assertThat(status).containsKey("actuator-ping");
        assertThat((java.util.Map<String, Object>) status.get("actuator-ping"))
                .containsEntry("status", "UP")
                .containsEntry("message", "healthy");
    }

    @Test
    void rejectsScriptEjectionWhenControlIsDisabled() {
        assertThatThrownBy(() -> functions.eject("test"))
                .isInstanceOf(PyException.class)
                .hasMessageContaining("PermissionError");
        verifyNoInteractions(lifecycleManager);
    }

    @Test
    void executesScriptEjectionWhenExplicitlyEnabled() {
        properties.setPythonControlEnabled(true);
        var report = new ProcessLifecycleManager.EjectionReport(
                "test", 2, true, Instant.EPOCH);
        when(lifecycleManager.ejectAndResurrect("test")).thenReturn(report);

        var result = functions.eject("test");

        assertThat(result)
                .containsEntry("status", "SUCCESS")
                .containsEntry("processesTerminated", 2L)
                .containsEntry("resurrectionTriggered", true);
        verify(lifecycleManager).ejectAndResurrect("test");
    }
}
