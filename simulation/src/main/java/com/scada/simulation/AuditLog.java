package com.scada.simulation;

import java.io.IOException;
import java.io.BufferedReader;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

final class AuditLog implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;

    AuditLog(Path path) throws IOException {
        channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock acquired = null;
        try {
            try {
                acquired = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                throw new IOException("audit log is already in use", e);
            }
            if (acquired == null) throw new IOException("audit log is already in use");
            verifyHistory();
            lock = acquired;
        } catch (IOException | RuntimeException e) {
            if (acquired != null) {
                try { acquired.close(); } catch (IOException closeFailure) { e.addSuppressed(closeFailure); }
            }
            try { channel.close(); } catch (IOException closeFailure) { e.addSuppressed(closeFailure); }
            throw e;
        }
    }

    private void verifyHistory() throws IOException {
        channel.position(0);
        BufferedReader reader = new BufferedReader(Channels.newReader(channel, StandardCharsets.UTF_8));
        StringBuilder line = new StringBuilder();
        UUID pendingId = null;
        String pendingType = null;
        boolean approved = false;
        int next;
        while ((next = reader.read()) != -1) {
            if (next != '\n') {
                if (line.length() >= 256) throw new IOException("invalid audit record");
                line.append((char) next);
                continue;
            }
            String[] fields = line.toString().split(" ", -1);
            line.setLength(0);
            if (fields.length != 3) throw new IOException("invalid audit record");
            UUID id;
            try {
                Instant.parse(fields[0]);
                id = UUID.fromString(fields[1]);
            } catch (IllegalArgumentException | DateTimeParseException e) {
                throw new IOException("invalid audit record", e);
            }
            String event = fields[2];
            if (event.equals("FAULT_INJECTED") && pendingId == null) continue;
            if ((event.equals("COMMAND_STARTED") || event.equals("RECOVERY_STARTED")) && pendingId == null) {
                pendingId = id;
                pendingType = event.startsWith("COMMAND") ? "COMMAND" : "RECOVERY";
                approved = false;
                continue;
            }
            if (pendingId == null || !pendingId.equals(id)) throw new IOException("invalid audit sequence");
            if (event.equals(pendingType + "_APPROVED") && !approved) {
                approved = true;
            } else if ((event.equals("COMMAND_REJECTED") && pendingType.equals("COMMAND") && !approved)
                    || (event.equals("COMMAND_APPLIED") && pendingType.equals("COMMAND") && approved)
                    || (event.equals("RECOVERY_COMPLETED") && pendingType.equals("RECOVERY") && approved)
                    || event.equals(pendingType + "_FAILED_IO")
                    || event.equals(pendingType + "_FAILED_INTERRUPTED")
                    || event.equals(pendingType + "_FAILED_RUNTIME")
                    || event.equals(pendingType + "_FAILED_ERROR")) {
                pendingId = null;
            } else {
                throw new IOException("invalid audit sequence");
            }
        }
        if (!line.isEmpty()) throw new IOException("audit log has an incomplete final record");
        if (pendingId != null) throw new IOException("audit log has an unresolved operation");
    }

    synchronized void record(String event, UUID id) throws IOException {
        ByteBuffer bytes = StandardCharsets.UTF_8.encode(Instant.now() + " " + id + " " + event + "\n");
        channel.position(channel.size());
        while (bytes.hasRemaining()) channel.write(bytes);
        channel.force(true);
    }

    @Override
    public void close() throws IOException {
        try (channel; lock) {
            // Both the lock and the file are released, preserving either close failure.
        }
    }
}
