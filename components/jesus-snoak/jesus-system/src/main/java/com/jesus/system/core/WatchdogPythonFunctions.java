package com.jesus.system.core;

import com.jesus.system.config.WatchdogProperties;
import com.snoak.py.PyException;
import com.snoak.py.spring.PythonFunction;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class WatchdogPythonFunctions {
    private final WatchdogProperties properties;
    private final ProcessLifecycleManager lifecycleManager;
    private final VitalsRegistry vitals;

    public WatchdogPythonFunctions(WatchdogProperties properties,
                                   ProcessLifecycleManager lifecycleManager,
                                   VitalsRegistry vitals) {
        this.properties = properties;
        this.lifecycleManager = lifecycleManager;
        this.vitals = vitals;
    }

    @PythonFunction("jesus_status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        vitals.snapshot().forEach((name, vital) -> {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("status", vital.status().name());
            detail.put("message", vital.message());
            detail.put("updated_at", vital.updatedAt().toEpochMilli());
            result.put(name, detail);
        });
        return result;
    }

    @PythonFunction("jesus_targets")
    public List<Long> targets() {
        return lifecycleManager.findTargetProcesses().stream()
                .map(ProcessHandle::pid)
                .toList();
    }

    @PythonFunction("jesus_eject")
    public Map<String, Object> eject(String reason) {
        if (!properties.isPythonControlEnabled()) {
            throw new PyException("PermissionError", "script-driven J.E.S.U.S recovery is disabled");
        }
        String safeReason = (reason == null || reason.isBlank())
                ? "SNOAK_PYTHON_TRIGGER"
                : reason;
        ProcessLifecycleManager.EjectionReport report =
                lifecycleManager.ejectAndResurrect(safeReason);
        return Map.of(
                "status", "SUCCESS",
                "reason", report.reason(),
                "processesTerminated", (long) report.processesTerminated(),
                "resurrectionTriggered", report.resurrectionTriggered(),
                "timestamp", report.timestamp().toEpochMilli()
        );
    }
}
