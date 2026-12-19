package cv.yuhtine.wamc.core;


import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A real {@link HttpServer} + {@link Router} + {@link WsHub} on an ephemeral port with a
 * recording {@link Router.Api}, so tests can exercise the exact production stack without a
 * Minecraft server.
 */
public final class TestServer implements AutoCloseable {

    public final Auth auth;
    public final TestApi api;
    public final WsHub hub;
    public Router router;
    public final HttpServer server;
    public final int port;
    public final String token;
    /** Every payload the hub received from WebSocket clients. */
    public final List<String> wsInbound = new CopyOnWriteArrayList<>();
    /** Every payload the application broadcast to WebSocket clients. */
    public final List<String> wsOutbound = new CopyOnWriteArrayList<>();

    public TestServer() throws Exception {
        Path dir = Files.createTempDirectory("wamc-test");
        auth = new Auth(dir.resolve("auth.secret"));
        auth.load();
        token = auth.token();

        api = new TestApi();
        server = new HttpServer("127.0.0.1", 0, 32, call -> router.handle(call),
                java.util.logging.Logger.getLogger("wamc-test"));
        hub = new WsHub(server, 8);
        router = new Router(auth, server, hub, api, java.util.logging.Logger.getLogger("wamc-test"),
                "127.0.0.1");
        hub.onMessage((client, text) -> {
            wsInbound.add(text);
            api.wsText(client, text);
        });
        // Mirror what the application does when it broadcasts an event.
        api.onBroadcast = payload -> hub.broadcast(payload);

        router.setAllowQueryToken(false);
        router.setRateLimit(240, 10_000L);
        server.start();
        port = server.localPort();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    public String wsUrl() {
        return "ws://127.0.0.1:" + port + "/ws";
    }

    /** Push an event to every connected client, like WaMCPlugin does. */
    public void broadcast(String json) {
        wsOutbound.add(json);
        hub.broadcast(json);
    }

    public void tearDown() {
        close();
    }

    @Override
    public void close() {
        try {
            hub.shutdown();
        } catch (Throwable ignored) {
            // already stopped
        }
        try {
            server.stop();
        } catch (Throwable ignored) {
            // already stopped
        }
    }

    /** Recording implementation of the plugin-facing API. */
    public static final class TestApi implements Router.Api {
        public final List<String> receivedMessages = new ArrayList<>();
        public final List<String> receivedBroadcasts = new ArrayList<>();
        public boolean docsEnabled = true;
        public String chatFormat = "chat";
        public String version = "1.1.0";
        public java.util.function.Consumer<String> onBroadcast = payload -> {};

        @Override
        public String indexJson() {
            return "{\"ok\":true,\"plugin\":\"WaMC\",\"version\":\"" + version + "\"}";
        }

        @Override
        public String healthJson() {
            return "{\"ok\":true,\"plugin\":\"WaMC\",\"version\":\"" + version + "\"}";
        }

        @Override
        public String statusJson() {
            return "{\"ok\":true,\"version\":\"" + version + "\"}";
        }

        @Override
        public String playersJson() {
            return "{\"ok\":true,\"players\":[],\"count\":0}";
        }

        @Override
        public String eventsJson(int limit) {
            return "{\"ok\":true,\"count\":0,\"events\":[]}";
        }

        @Override
        public String broadcastJson(String raw) {
            if (raw == null || raw.isBlank()) return "{\"ok\":false,\"error\":\"message kosong\"}";
            receivedBroadcasts.add(raw);
            onBroadcast.accept("{\"type\":\"broadcast\",\"data\":{\"formatted\":\"" + raw + "\"}}");
            return "{\"ok\":true,\"delivered\":0}";
        }

        @Override
        public String messageJson(java.util.Map<String, String> fields) {
            String message = fields.getOrDefault("message", "");
            if (message.isBlank()) return "{\"ok\":false,\"error\":\"field 'message' kosong\"}";
            receivedMessages.add(message);
            return "{\"ok\":true,\"delivered\":0}";
        }

        @Override
        public void wsText(WsClient client, String text) {
            if ("ping".equals(text)) {
                client.send("{\"type\":\"pong\"}");
            } else {
                client.send("{\"ok\":true,\"echo\":\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
            }
        }

        @Override
        public String apiVersion() {
            return version;
        }

        @Override
        public String docsHtml(String baseUrl, String wsUrl) {
            return "<!DOCTYPE html><html><head><title>WaMC docs</title></head><body>docs "
                    + baseUrl + " " + wsUrl + "</body></html>";
        }

        @Override
        public boolean docsEnabled() {
            return docsEnabled;
        }

        @Override
        public byte[] logoBytes() {
            return "PNG".getBytes(StandardCharsets.UTF_8);
        }
    }
}