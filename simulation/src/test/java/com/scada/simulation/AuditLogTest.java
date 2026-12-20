package com.scada.simulation;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class AuditLogTest {
    @TempDir Path tempDir;

    @Test
    void detectsSameSizeContentChanges() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (AuditLog audit = new AuditLog(log)) {
            audit.record("FAULT_INJECTED", UUID.randomUUID());
            byte[] data = Files.readAllBytes(log);
            data[0] = data[0] == '1' ? (byte) '2' : (byte) '1';
            Files.write(log, data, StandardOpenOption.TRUNCATE_EXISTING);
            assertThrows(IOException.class, audit::verifyUnchanged);
            assertThrows(IOException.class, () -> audit.record("FAULT_INJECTED", UUID.randomUUID()));
        }
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void detectsReplacementWhereFileKeysAreAvailable() throws Exception {
        Path log = tempDir.resolve("audit.log");
        Path replacement = tempDir.resolve("replacement.log");
        try (AuditLog audit = new AuditLog(log)) {
            Files.writeString(replacement, "");
            Files.move(replacement, log, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (Files.readAttributes(log, java.nio.file.attribute.BasicFileAttributes.class).fileKey() != null) {
                assertThrows(IOException.class, audit::verifyUnchanged);
            }
        }
    }

    @Test
    void detectsPermissionChangesWhereSupported() throws Exception {
        Path log = tempDir.resolve("audit.log");
        try (AuditLog audit = new AuditLog(log)) {
            if (!Files.getFileStore(log).supportsFileAttributeView("posix")) return;
            Set<PosixFilePermission> original = Files.getPosixFilePermissions(log);
            Set<PosixFilePermission> changed = new java.util.HashSet<>(original);
            if (!changed.add(PosixFilePermission.OTHERS_READ)) changed.remove(PosixFilePermission.OTHERS_READ);
            Files.setPosixFilePermissions(log, changed);
            assertTrue(Files.getPosixFilePermissions(log).equals(changed));
            assertThrows(IOException.class, audit::verifyUnchanged);
        }
    }
}
