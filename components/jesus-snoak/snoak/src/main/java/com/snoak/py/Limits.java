package com.snoak.py;

/**
 * Sandbox limits applied to every script execution.
 *
 * @param maxSteps          maximum evaluated AST nodes
 * @param maxCallDepth      maximum nested Python function calls
 * @param maxMillis         wall-clock budget in milliseconds (0 = unlimited)
 * @param maxOutputChars    maximum characters written by print()
 * @param maxCollectionSize maximum size of strings/lists created by repetition and range-to-list conversion
 */
public record Limits(long maxSteps, int maxCallDepth, long maxMillis, long maxOutputChars, long maxCollectionSize) {
    public static Limits defaults() { return new Limits(5_000_000L, 200, 5_000L, 1_000_000L, 10_000_000L); }

    public Limits withMaxSteps(long v) { return new Limits(v, maxCallDepth, maxMillis, maxOutputChars, maxCollectionSize); }

    public Limits withMaxCallDepth(int v) { return new Limits(maxSteps, v, maxMillis, maxOutputChars, maxCollectionSize); }

    public Limits withMaxMillis(long v) { return new Limits(maxSteps, maxCallDepth, v, maxOutputChars, maxCollectionSize); }

    public Limits withMaxOutputChars(long v) { return new Limits(maxSteps, maxCallDepth, maxMillis, v, maxCollectionSize); }
}
