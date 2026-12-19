package com.snoak.py;

import java.io.DataOutputStream;
import java.io.IOException;

final class QuartzWorker {
    private QuartzWorker() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("expected one worker mode");
        }
        QuartzEngine.loadNativeLibrary();
        if ("--probe".equals(args[0])) {
            System.out.write(1);
            System.out.flush();
            return;
        }
        if (!"--execute".equals(args[0])) {
            throw new IllegalArgumentException("unknown worker mode");
        }
        byte[] code = System.in.readNBytes(257);
        if (code.length > 256 || System.in.read() != -1) {
            throw new IllegalArgumentException("bytecode exceeds 256 bytes");
        }
        DataOutputStream output = new DataOutputStream(System.out);
        output.writeLong(QuartzEngine.executeNativeInWorker(code));
        output.flush();
    }
}
