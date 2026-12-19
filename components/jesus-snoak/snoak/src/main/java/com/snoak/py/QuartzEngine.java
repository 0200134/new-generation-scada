package com.snoak.py;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Optional native execution of Quartz's bounded integer-bytecode subset.
 * Native code runs in a short-lived child JVM, not in the caller's JVM.
 * This is not a class-file loader or a replacement for Snoak's sandbox.
 */
public final class QuartzEngine {
    private static final long WORKER_TIMEOUT_MILLIS = 5_000;
    private static final int MAX_WORKER_OUTPUT = Long.BYTES;

    public enum Status {
        SUCCESS, INVALID_PROGRAM, STACK_UNDERFLOW, STACK_OVERFLOW,
        INVALID_METHOD, INVALID_LOCAL_ACCESS, FRAME_OVERFLOW, RETURN_TYPE_MISMATCH
    }

    public record Result(Status status, int value) {}

    private QuartzEngine() {}

    /** Checks that the optional native library can be loaded by an isolated worker. */
    public static QuartzEngine load() {
        runWorker("--probe", new byte[0], 1);
        return new QuartzEngine();
    }

    /**
     * Executes at most 256 bytes of the supported straight-line integer instructions in a
     * child JVM. The worker is forcibly terminated if it exceeds five seconds.
     */
    public Result execute(byte[] code) {
        Objects.requireNonNull(code, "code");
        if (code.length > 256) {
            throw new IllegalArgumentException("bytecode exceeds 256 bytes");
        }
        byte[] response = runWorker("--execute", code, Long.BYTES);
        long packed = ByteBuffer.wrap(response).getLong();
        int status = (int) (packed >>> 32);
        if (status < 0 || status >= Status.values().length) {
            throw new IllegalStateException("Quartz worker returned invalid status: " + status);
        }
        return new Result(Status.values()[status], (int) packed);
    }

    private static byte[] runWorker(String mode, byte[] input, int expectedOutputBytes) {
        Process process;
        try {
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            String javaExecutable = Path.of(System.getProperty("java.home"), "bin", executable).toString();
            process = new ProcessBuilder(javaExecutable,
                    "--enable-native-access=ALL-UNNAMED",
                    "-Djava.library.path=" + System.getProperty("java.library.path", ""),
                    "-cp", System.getProperty("java.class.path"),
                    QuartzWorker.class.getName(), mode)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        } catch (IOException e) {
            throw new IllegalStateException("could not start Quartz worker", e);
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream(expectedOutputBytes);
        AtomicReference<IOException> readFailure = new AtomicReference<>();
        Thread reader = Thread.ofVirtual().start(() -> readWorkerOutput(process, output, readFailure));
        try {
            try (OutputStream stdin = process.getOutputStream()) {
                stdin.write(input);
            }
            if (!process.waitFor(WORKER_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                terminate(process);
                throw new IllegalStateException("Quartz worker timed out after 5 seconds");
            }
            reader.join(1000);
            if (reader.isAlive()) {
                terminate(process);
                throw new IllegalStateException("Quartz worker output stream did not close");
            }
            IOException outputFailure = readFailure.get();
            if (outputFailure != null
                    && "Quartz worker output exceeded limit".equals(outputFailure.getMessage())) {
                throw new IllegalStateException("Quartz worker output exceeded 8 bytes", outputFailure);
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("Quartz worker exited with code " + process.exitValue());
            }
            if (outputFailure != null) {
                throw new IllegalStateException("could not read Quartz worker output", outputFailure);
            }
            if (output.size() != expectedOutputBytes) {
                throw new IllegalStateException(
                    "Quartz worker returned " + output.size() + " response bytes; expected "
                        + expectedOutputBytes);
            }
            return output.toByteArray();
        } catch (IOException e) {
            terminate(process);
            throw new IllegalStateException("could not communicate with Quartz worker", e);
        } catch (InterruptedException e) {
            terminate(process);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for Quartz worker", e);
        } finally {
            terminate(process);
        }
    }

    private static void readWorkerOutput(Process process, ByteArrayOutputStream output,
                                         AtomicReference<IOException> failure) {
        try (InputStream stdout = process.getInputStream()) {
            byte[] buffer = new byte[64];
            int count;
            while ((count = stdout.read(buffer)) != -1) {
                if (count > MAX_WORKER_OUTPUT - output.size()) {
                    failure.set(new IOException("Quartz worker output exceeded limit"));
                    terminate(process);
                    return;
                }
                output.write(buffer, 0, count);
            }
        } catch (IOException e) {
            failure.compareAndSet(null, e);
        }
    }

    private static void terminate(Process process) {
        process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    static void loadNativeLibrary() {
        System.loadLibrary("quartz_jni");
    }

    private static synchronized native long executeNative(byte[] code);

    static long executeNativeInWorker(byte[] code) {
        return executeNative(code);
    }
}
