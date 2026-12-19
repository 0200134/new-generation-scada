package com.snoak.py;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Explicit, simulation-only runner for a trusted xai_ada executable. */
public final class XaiSimulator {
    private static final int MAX_OUTPUT = 65_536;
    private static final long MAX_TIMEOUT_MILLIS = 300_000;

    public record Result(int exitCode, String output) {}

    private XaiSimulator() {}

    /**
     * Runs the supplied executable without a shell, merging stdout and stderr.
     * Nonzero exit codes are returned to the caller, not treated as success.
     */
    public static Result run(Path executable, Duration timeout)
            throws IOException, InterruptedException {
        Objects.requireNonNull(executable, "executable");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()
                || timeout.compareTo(Duration.ofMillis(MAX_TIMEOUT_MILLIS)) > 0
                || timeout.toMillis() == 0) {
            throw new IllegalArgumentException("timeout must be between 1 ms and 5 minutes");
        }

        Process process = new ProcessBuilder(executable.toAbsolutePath().toString())
            .redirectErrorStream(true)
            .start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicReference<IOException> failure = new AtomicReference<>();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream stream = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (count > MAX_OUTPUT - output.size()) {
                        failure.set(new IOException("simulator output exceeds 65536 bytes"));
                        process.destroyForcibly();
                        return;
                    }
                    output.write(buffer, 0, count);
                }
            } catch (IOException e) {
                failure.compareAndSet(null, e);
            }
        });

        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IOException("simulator timed out");
            }
            reader.join(1000);
            if (reader.isAlive()) {
                throw new IOException("simulator output stream did not close");
            }
            if (failure.get() != null) {
                throw failure.get();
            }
            return new Result(process.exitValue(), output.toString(StandardCharsets.UTF_8));
        } finally {
            process.destroyForcibly();
            process.getInputStream().close();
        }
    }
}
