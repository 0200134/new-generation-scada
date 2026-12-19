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
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

final class AuditLog implements AutoCloseable {
    private record Digests(MessageDigest content, MessageDigest continuation) {}

    private final FileChannel channel;
    private final FileLock lock;
    private final Path path;
    private Object fileKey;
    private Set<PosixFilePermission> permissions;
    private long expectedSize;
    private byte[] expectedDigest;

    AuditLog(Path path) throws IOException {
        this.path = path.toAbsolutePath();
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
            BasicFileAttributes attributes = attributes();
            fileKey = attributes.fileKey();
            permissions = permissions();
            expectedSize = channel.size();
            expectedDigest = digests().content().digest();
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

    private BasicFileAttributes attributes() throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw new IOException("audit log is not a regular file");
        return attributes;
    }

    private Set<PosixFilePermission> permissions() throws IOException {
        if (!Files.getFileStore(path).supportsFileAttributeView("posix")) return null;
        return Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
    }

    private Digests digests() throws IOException {
        MessageDigest content;
        MessageDigest continuation;
        try {
            content = MessageDigest.getInstance("SHA-256");
            continuation = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is unavailable", e);
        }
        ByteBuffer buffer = ByteBuffer.allocate(8192);
        long offset = 0;
        while (offset < expectedSize) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), expectedSize - offset));
            int count = channel.read(buffer, offset);
            if (count <= 0) throw new IOException("audit log changed while reading");
            offset += count;
            buffer.flip();
            content.update(buffer.asReadOnlyBuffer());
            continuation.update(buffer);
        }
        return new Digests(content, continuation);
    }

    synchronized void verifyUnchanged() throws IOException {
        checkedDigest();
    }

    private MessageDigest checkedDigest() throws IOException {
        BasicFileAttributes current = attributes();
        if ((fileKey != null && !fileKey.equals(current.fileKey()))
                || !java.util.Objects.equals(permissions, permissions())
                || channel.size() != expectedSize || current.size() != expectedSize) {
            throw new IOException("audit log changed outside this process");
        }
        Digests checked = digests();
        if (!Arrays.equals(expectedDigest, checked.content().digest())) {
            throw new IOException("audit log changed outside this process");
        }
        return checked.continuation();
    }

    synchronized void record(String event, UUID id) throws IOException {
        MessageDigest updated = checkedDigest();
        ByteBuffer bytes = StandardCharsets.UTF_8.encode(Instant.now() + " " + id + " " + event + "\n");
        int length = bytes.remaining();
        updated.update(bytes.asReadOnlyBuffer());
        channel.position(channel.size());
        while (bytes.hasRemaining()) channel.write(bytes);
        channel.force(true);
        expectedSize += length;
        expectedDigest = updated.digest();
    }

    @Override
    public void close() throws IOException {
        try (channel; lock) {
            // Both the lock and the file are released, preserving either close failure.
        }
    }
}
