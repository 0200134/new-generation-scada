package com.snoak.py;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Minimal CLI: {@code java -cp target/classes com.snoak.py.Main script.snk} runs a file,
 * or with no arguments reads the script from stdin. Exit code is 0 on success, 1 on a script
 * error (message printed to stderr).
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws IOException {
        System.exit(run(args));
    }

    /** Testable core: returns the process exit code instead of calling {@link System#exit}. */
    static int run(String[] args) throws IOException {
        // Both inputs are UTF-8 regardless of the platform's default charset (Files.readString is UTF-8 too).
        String source = args.length > 0
                ? Files.readString(Path.of(args[0]))
                : new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        PythonEngine engine = new PythonEngine(Limits.defaults());
        PythonEngine.Outcome o = engine.runSafe(source, Map.of());
        System.out.print(o.output());
        if (!o.ok()) {
            System.err.println(o.errorMessage());
            return 1;
        }
        return 0;
    }
}
