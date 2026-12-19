package com.scada.simulation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

final class PolicyClient {
    record Context(boolean authorized, boolean interlock, boolean fresh, boolean twoPerson) {}

    private final Path executable;

    PolicyClient(Path executable) {
        this.executable = executable.toAbsolutePath();
    }

    boolean permits(int value, Context context) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(executable.toString(), Integer.toString(value),
                Boolean.toString(context.authorized()), Boolean.toString(context.interlock()),
                Boolean.toString(context.fresh()), Boolean.toString(context.twoPerson()))
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                throw new IOException("Rust policy process timed out");
            }
            if (process.exitValue() != 0) {
                throw new IOException("Rust policy process failed: " + process.exitValue());
            }
            byte[] bytes;
            try (var input = process.getInputStream()) {
                bytes = input.readNBytes(32);
            }
            String result = new String(bytes, StandardCharsets.US_ASCII);
            return switch (result) {
                case "PERMIT\n" -> true;
                case "REJECT\n", "QUARANTINE\n" -> false;
                default -> throw new IOException("invalid Rust policy response");
            };
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor();
            }
            try {
                process.getInputStream().close();
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // Process streams are auxiliary resources; process termination is already guaranteed.
            }
        }
    }
}
