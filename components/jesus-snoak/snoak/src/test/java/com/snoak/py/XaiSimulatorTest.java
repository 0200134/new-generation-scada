package com.snoak.py;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@EnabledOnOs(OS.LINUX)
class XaiSimulatorTest {
    @TempDir Path temp;

    private Path script(String body) throws IOException {
        Path path = temp.resolve("simulator");
        Files.writeString(path, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(path, Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE));
        return path;
    }

    @Test
    void capturesOutputAndNonzeroExit() throws Exception {
        XaiSimulator.Result result = XaiSimulator.run(
            script("printf 'simulation\\n'; printf 'warning\\n' >&2; exit 7"),
            Duration.ofSeconds(2));
        assertEquals(7, result.exitCode());
        assertEquals("simulation\nwarning\n", result.output());
    }

    @Test
    void rejectsTimeoutAndExcessOutput() throws Exception {
        IOException timeout = assertThrows(IOException.class, () -> XaiSimulator.run(
            script("exec sleep 2"), Duration.ofMillis(20)));
        assertTrue(timeout.getMessage().contains("timed out"));
        IOException output = assertThrows(IOException.class, () -> XaiSimulator.run(
            script("exec head -c 70000 /dev/zero"), Duration.ofSeconds(2)));
        assertTrue(output.getMessage().contains("output exceeds"));
    }
}
