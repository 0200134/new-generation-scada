package com.scada.simulation;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;

final class VirtualPlant implements AutoCloseable {
    record Snapshot(boolean healthy, int setpoint, int output, int recoveries) {}

    private final HttpServer server;
    private final AtomicBoolean closed = new AtomicBoolean();
    private boolean healthy = true;
    private int setpoint;
    private int output;
    private int recoveries;

    VirtualPlant() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/health", exchange -> {
            try {
                exchange.sendResponseHeaders(snapshot().healthy() ? 200 : 503, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    String healthEndpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/health";
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(healthy, setpoint, output, recoveries);
    }

    synchronized void apply(int value, int calculatedOutput) {
        if (!healthy) {
            throw new IllegalStateException("virtual plant is faulted");
        }
        setpoint = value;
        output = calculatedOutput;
    }

    synchronized void fault() {
        healthy = false;
        setpoint = 0;
        output = 0;
    }

    synchronized void recover() {
        if (healthy || setpoint != 0 || output != 0) {
            throw new IllegalStateException("virtual plant is not in the expected fault state");
        }
        setpoint = 0;
        output = 0;
        recoveries++;
        healthy = true;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            server.stop(0);
        }
    }
}
