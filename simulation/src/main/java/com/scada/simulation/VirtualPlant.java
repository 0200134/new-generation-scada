package com.scada.simulation;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

final class VirtualPlant implements AutoCloseable {
    record Snapshot(boolean healthy, int setpoint, int output, int recoveries) {}

    private final HttpServer server;
    private final ScheduledExecutorService decoyScheduler;
    private final Semaphore decoySlots = new Semaphore(4);
    private final AtomicBoolean closed = new AtomicBoolean();
    private boolean healthy = true;
    private int setpoint;
    private int output;
    private int recoveries;

    VirtualPlant() throws IOException {
        this(Boolean.getBoolean("scada.simulation.decoy"));
    }

    VirtualPlant(boolean decoyEnabled) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        decoyScheduler = decoyEnabled ? Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "simulation-decoy");
            thread.setDaemon(true);
            return thread;
        }) : null;
        server.createContext("/health", exchange -> {
            try {
                exchange.sendResponseHeaders(snapshot().healthy() ? 200 : 503, -1);
            } finally {
                exchange.close();
            }
        });
        if (decoyEnabled) {
            server.createContext("/.well-known/scada-decoy", exchange -> {
                if (!exchange.getRequestURI().getPath().equals("/.well-known/scada-decoy")) {
                    try {
                        exchange.sendResponseHeaders(404, -1);
                    } finally {
                        exchange.close();
                    }
                    return;
                }
                System.getLogger(VirtualPlant.class.getName()).log(System.Logger.Level.WARNING,
                        "simulation decoy accessed from {0}", exchange.getRemoteAddress().getAddress());
                if (!decoySlots.tryAcquire()) {
                    try {
                        exchange.sendResponseHeaders(429, -1);
                    } finally {
                        exchange.close();
                    }
                    return;
                }
                try {
                    decoyScheduler.schedule(() -> {
                        try {
                            exchange.sendResponseHeaders(404, -1);
                        } catch (IOException e) {
                            System.getLogger(VirtualPlant.class.getName()).log(
                                    System.Logger.Level.WARNING, "simulation decoy response failed", e);
                        } finally {
                            exchange.close();
                            decoySlots.release();
                        }
                    }, 250, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException e) {
                    decoySlots.release();
                    exchange.close();
                }
            });
        }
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
            if (decoyScheduler != null) decoyScheduler.shutdownNow();
        }
    }
}
