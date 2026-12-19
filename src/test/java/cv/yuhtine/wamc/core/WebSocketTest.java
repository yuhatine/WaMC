package cv.yuhtine.wamc.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** WebSocket protocol, authentication and lifecycle tests. */
class WebSocketTest {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private Map<String, String> tokenHeader(TestServer s) {
        return Map.of("X-WaMC-Token", s.token);
    }

    private long await(long timeoutMs, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return System.currentTimeMillis();
            Thread.sleep(20);
        }
        return condition.getAsBoolean() ? System.currentTimeMillis() : -1;
    }

    @Test
    void upgradeIsAuthenticatedAndSendsHello() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded(), ws.statusLine());
            assertNotNull(ws.awaitTextContaining("\"type\":\"hello\"", 4000));
            assertEquals(1, s.hub.size());
        }
    }

    @Test
    void handshakeWithoutTokenIsRejected() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", Map.of(), 5000)) {
            assertTrue(ws.statusLine().contains("401"), ws.statusLine());
            assertEquals(0, s.hub.size());
        }
    }

    @Test
    void handshakeWithWrongTokenIsRejected() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", Map.of("X-WaMC-Token", "salah"), 5000)) {
            assertTrue(ws.statusLine().contains("401"), ws.statusLine());
        }
    }

    @Test
    void handshakeWithWrongVersionIsRejectedAndAdvertises13() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000, "8")) {
            assertTrue(ws.statusLine().contains("426"), ws.statusLine());
            assertEquals(0, s.hub.size());
        }
    }

    @Test
    void httpGetWithoutUpgradeIsRejected() throws Exception {
        try (TestServer s = new TestServer()) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                            URI.create(s.baseUrl() + "/ws"))
                    .header("X-WaMC-Token", s.token)
                    .timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(426, response.statusCode());
        }
    }

    @Test
    void pingReceivesPong() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded());
            ws.sendPing();
            long deadline = System.currentTimeMillis() + 4000;
            while (ws.pongs() == 0 && System.currentTimeMillis() < deadline) {
                ws.readFrame(null, 300);
            }
            assertTrue(ws.pongs() > 0, "pong tidak diterima");
        }
    }

    @Test
    void clientMessageReachesApplicationAndGetsAck() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded());

            ws.sendText("ping");
            assertNotNull(ws.awaitTextContaining("pong", 4000));

            ws.sendText("halo dari client");
            assertNotNull(ws.awaitTextContaining("halo dari client", 4000));
            assertTrue(s.wsInbound.contains("halo dari client"));
        }
    }

    @Test
    void broadcastReachesEveryClient() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient first = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000);
             RawWsClient second = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(first.isUpgraded());
            assertTrue(second.isUpgraded());
            // Upgrade 101 ditulis sebelum hub.add(); tunggu keduanya terdaftar dulu.
            assertTrue(await(4000, () -> s.hub.size() == 2) > 0, "kedua client harus terdaftar di hub");

            s.broadcast("{\"type\":\"chat\",\"data\":{\"formatted\":\"*Steve*: halo\"}}");

            assertNotNull(first.awaitTextContaining("formatted", 4000));
            assertNotNull(second.awaitTextContaining("formatted", 4000));
            assertEquals(1, s.wsOutbound.size());
        }
    }

    @Test
    void unmaskedClientFrameClosesWith1002() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded());
            ws.sendFrame(0x1, "illegal".getBytes(StandardCharsets.UTF_8), false);
            assertEquals(1002, ws.awaitClose(4000));
        }
    }

    @Test
    void invalidUtf8ClosesWith1007() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded());
            ws.sendFrame(0x1, new byte[] { (byte) 0xFF, (byte) 0xFE, (byte) 0xFF }, true);
            assertEquals(1007, ws.awaitClose(4000));
        }
    }

    @Test
    void closeHandshakeEchoesClientCode() throws Exception {
        try (TestServer s = new TestServer();
             RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded());
            ws.sendClose(1000, "selesai");
            assertEquals(1000, ws.awaitClose(4000));
            await(3000, () -> s.hub.size() == 0);
            assertEquals(0, s.hub.size());
        }
    }

    @Test
    void abruptDisconnectRemovesClientFromHub() throws Exception {
        TestServer s = new TestServer();
        try (RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
            assertTrue(ws.isUpgraded());
            // 101 ditulis sebelum hub.add(); tunggu registrasi dulu supaya tidak race.
            assertTrue(await(3000, () -> s.hub.size() == 1) > 0, "client harus terdaftar di hub");
        } // socket closed without a close frame
        assertTrue(await(4000, () -> s.hub.size() == 0) > 0, "hub harus dibersihkan setelah disconnect");
        s.close();
    }

    @Test
    void maxClientsIsEnforced() throws Exception {
        try (TestServer s = new TestServer()) {
            java.util.List<RawWsClient> clients = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                RawWsClient client = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000);
                assertTrue(client.isUpgraded(), "client ke-" + i);
                final int expectedSize = i + 1;
                assertTrue(await(3000, () -> s.hub.size() == expectedSize) > 0,
                        "client ke-" + i + " harus terdaftar di hub");
                clients.add(client);
            }
            RawWsClient extra = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000);
            assertTrue(extra.isUpgraded());
            assertEquals(1008, extra.awaitClose(4000));
            extra.close();
            for (RawWsClient client : clients) client.close();
            await(4000, () -> s.hub.size() == 0);
            assertEquals(0, s.hub.size());
        }
    }

    @Test
    void handshakeWithoutUpgradeHeadersIsRejected() throws Exception {
        try (TestServer s = new TestServer();
             Socket socket = new Socket("127.0.0.1", s.port)) {
            socket.setSoTimeout(4000);
            String request = "GET /ws HTTP/1.1\r\nHost: x\r\nX-WaMC-Token: " + s.token + "\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            byte[] buffer = new byte[64];
            int read = socket.getInputStream().read(buffer);
            String status = new String(buffer, 0, Math.max(read, 0), StandardCharsets.ISO_8859_1);
            if (!status.contains("426")) fail("dijemput " + status);
            assertEquals(0, s.hub.size());
        }
    }

    @Test
    void manySequentialConnectionsDoNotLeakSlots() throws Exception {
        try (TestServer s = new TestServer()) {
            for (int i = 0; i < 12; i++) {
                try (RawWsClient ws = RawWsClient.connect(s.port, "/ws", tokenHeader(s), 5000)) {
                    assertTrue(ws.isUpgraded());
                }
            }
            assertTrue(await(5000, () -> s.hub.size() == 0) > 0);
            assertTrue(await(5000, () -> s.server.connections() == 0) > 0,
                    "slot koneksi harus dilepas setelah klien ditutup");
        }
    }
}