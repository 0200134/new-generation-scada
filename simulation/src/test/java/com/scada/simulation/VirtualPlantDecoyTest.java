package com.scada.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class VirtualPlantDecoyTest {
    @Test
    void decoyDelaysWithoutBlockingHealth() throws Exception {
        try (VirtualPlant plant = new VirtualPlant(true); HttpClient client = HttpClient.newHttpClient()) {
            String base = plant.healthEndpoint().replace("/health", "");
            long start = System.nanoTime();
            var decoy = client.sendAsync(HttpRequest.newBuilder(URI.create(base + "/.well-known/scada-decoy"))
                    .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.discarding());
            var health = client.send(HttpRequest.newBuilder(URI.create(plant.healthEndpoint()))
                    .timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(200, health.statusCode());
            assertEquals(404, decoy.get(5, TimeUnit.SECONDS).statusCode());
            assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(200));
        }
    }

    @Test
    void decoyBoundsOutstandingDelayedResponses() throws Exception {
        try (VirtualPlant plant = new VirtualPlant(true)) {
            int port = URI.create(plant.healthEndpoint()).getPort();
            Socket[] sockets = new Socket[5];
            try {
                for (int i = 0; i < sockets.length; i++) {
                    sockets[i] = new Socket("127.0.0.1", port);
                    sockets[i].setSoTimeout(5000);
                }
                for (Socket socket : sockets) {
                    socket.getOutputStream().write(("GET /.well-known/scada-decoy HTTP/1.1\r\n"
                            + "Host: localhost\r\nConnection: close\r\n\r\n")
                            .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                }
                int delayed = 0;
                int refused = 0;
                for (Socket socket : sockets) {
                    String status = new java.io.BufferedReader(new java.io.InputStreamReader(
                            socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII)).readLine();
                    if (status.contains(" 404 ")) delayed++;
                    if (status.contains(" 429 ")) refused++;
                }
                assertEquals(4, delayed);
                assertEquals(1, refused);
            } finally {
                for (Socket socket : sockets) if (socket != null) socket.close();
            }
        }
    }
}
