package com.snoak.py;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    private InputStream origIn;
    private PrintStream origOut;
    private PrintStream origErr;

    @BeforeEach
    void save() { origIn = System.in; origOut = System.out; origErr = System.err; }

    @AfterEach
    void restore() { System.setIn(origIn); System.setOut(origOut); System.setErr(origErr); }

    @Test
    void runsAFileArgumentAndPrintsOutput(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("hello.snk");
        Files.writeString(script, "print(sum(range(5)))");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        assertEquals(0, Main.run(new String[] {script.toString()}));
        assertEquals("10\n", out.toString(StandardCharsets.UTF_8));
    }

    @Test
    void readsStdinAndReturnsNonZeroOnScriptError() throws Exception {
        System.setIn(new ByteArrayInputStream("1/0".getBytes(StandardCharsets.UTF_8)));
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(1, Main.run(new String[0]));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("ZeroDivisionError"));
    }

    @Test
    void stdinIsDecodedAsUtf8WhateverTheDefaultCharset() throws Exception {
        System.setIn(new ByteArrayInputStream("print(len('한글'))".getBytes(StandardCharsets.UTF_8)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        assertEquals(0, Main.run(new String[0]));
        assertEquals("2\n", out.toString(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsOversizedStdinBeforeParsing() throws Exception {
        System.setIn(new ByteArrayInputStream("x".repeat(Main.MAX_SOURCE_CHARS * 4 + 1).getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> Main.run(new String[0]));
    }

    @Test
    void rejectsOversizedFileArgument(@TempDir Path dir) throws Exception {
        Path script = dir.resolve("oversized.snk");
        Files.writeString(script, "x".repeat(Main.MAX_SOURCE_CHARS + 1));
        assertThrows(IOException.class, () -> Main.run(new String[] {script.toString()}));
    }
}
