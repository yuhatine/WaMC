package cv.yuhtine.wamc.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/** HTTP routing for the Webhook / REST endpoints and the WebSocket upgrade. */
public final class Router implements HttpServer.Handler {

    /** Implemented by the plugin: turns requests into bridge actions. */
    public interface Api {
        String indexJson();

        String healthJson();

        String statusJson();

        String playersJson();

        String eventsJson(int limit);

        String broadcastJson(String raw);

        String messageJson(Map<String, String> fields);

        void wsText(WsClient client, String text);

        /** Plugin version, sent in the WebSocket {@code hello} frame. */
        String apiVersion();

        /** Full HTML documentation page (served at {@code /} in a browser and {@code /docs}). */
        String docsHtml(String baseUrl, String wsUrl);

        /** Whether the HTML documentation page is enabled (docs.enabled). */
        boolean docsEnabled();

        /** Raw bytes for {@code /logo.png}. */
        byte[] logoBytes();
    }


    private final Auth auth;
    private final HttpServer server;
    private final WsHub hub;
    private final Api api;
    private final Logger logger;
    private final String bind;
    private volatile RateLimiter rateLimiter = new RateLimiter(240, 10_000L);

    private volatile byte[] resourcePack = new byte[0];
    private volatile boolean allowQueryToken = false;

    public Router(Auth auth, HttpServer server, WsHub hub, Api api, Logger logger, String bind) {
        this.auth = auth;
        this.server = server;
        this.hub = hub;
        this.api = api;
        this.logger = logger;
        this.bind = bind == null || bind.isBlank() ? "0.0.0.0" : bind;
    }

    public void setResourcePack(byte[] bytes) {
        this.resourcePack = bytes == null ? new byte[0] : bytes;
    }

    public void setAllowQueryToken(boolean allowed) {
        this.allowQueryToken = allowed;
    }

    /** Configure the per-IP rate limit (requests per window). */
    public void setRateLimit(int maxRequests, long windowMs) {
        this.rateLimiter = new RateLimiter(maxRequests, windowMs);
    }

    /** Visible for diagnostics / tests. */
    public RateLimiter rateLimiter() {
        return rateLimiter;
    }

    @Override
    public boolean handle(HttpCall call) throws IOException {
        try {
            if (rateLimited(call)) {
                call.json(429, error("rate limit"));
                return call.keepAlive();
            }
            if ("OPTIONS".equals(call.method)) {
                call.empty(204);
                return call.keepAlive();
            }

            boolean post = "POST".equals(call.method);
            boolean get = "GET".equals(call.method) || "HEAD".equals(call.method);

            switch (call.path) {
                case "/" -> {
                    if (requireRead(call)) serveDocs(call);
                }
                case "/docs", "/docs/" -> {
                    if (requireRead(call)) serveDocs(call);
                }
                case "/api", "/api/v1" -> {
                    if (requireRead(call)) call.json(200, api.indexJson());
                }
                case "/health" -> {
                    if (requireRead(call)) call.json(200, api.healthJson());
                }
                case "/pack.zip" -> {
                    if (requireRead(call)) call.respond(200, "application/zip", resourcePack);
                }
                case "/logo.png" -> {
                    if (requireRead(call)) call.respond(200, "image/png", api.logoBytes());
                }
                case "/ws" -> {
                    handleWebSocket(call);
                    return false;
                }
                case "/webhook", "/api/v1/webhook", "/api/v1/message" -> {
                    if (!authorized(call)) {
                        call.json(401, error("token tidak valid"));
                        return call.keepAlive();
                    }
                    if (!post) {
                        call.json(405, error("gunakan POST"));
                        return call.keepAlive();
                    }
                    call.json(200, api.messageJson(fields(call)));
                    return call.keepAlive();
                }
                case "/api/v1/broadcast" -> {
                    if (!authorized(call)) {
                        call.json(401, error("token tidak valid"));
                        return call.keepAlive();
                    }
                    if (!post) {
                        call.json(405, error("gunakan POST"));
                        return call.keepAlive();
                    }
                    String raw = fields(call).getOrDefault("message", "");
                    call.json(200, api.broadcastJson(raw));
                    return call.keepAlive();
                }
                case "/api/v1/status" -> {
                    if (!authorized(call)) {
                        call.json(401, error("token tidak valid"));
                        return call.keepAlive();
                    }
                    if (!get) {
                        call.json(405, error("gunakan GET"));
                        return call.keepAlive();
                    }
                    call.json(200, api.statusJson());
                    return call.keepAlive();
                }
                case "/api/v1/players" -> {
                    if (!authorized(call)) {
                        call.json(401, error("token tidak valid"));
                        return call.keepAlive();
                    }
                    if (!get) {
                        call.json(405, error("gunakan GET"));
                        return call.keepAlive();
                    }
                    call.json(200, api.playersJson());
                    return call.keepAlive();
                }
                case "/api/v1/events" -> {
                    if (!authorized(call)) {
                        call.json(401, error("token tidak valid"));
                        return call.keepAlive();
                    }
                    if (!get) {
                        call.json(405, error("gunakan GET"));
                        return call.keepAlive();
                    }
                    int limit = 25;
                    String rawLimit = call.query("limit");
                    if (!rawLimit.isEmpty()) {
                        try {
                            limit = Math.max(1, Math.min(200, Integer.parseInt(rawLimit)));
                        } catch (NumberFormatException ignored) {
                            // keep default
                        }
                    }
                    call.json(200, api.eventsJson(limit));
                    return call.keepAlive();
                }
                default -> call.json(404, error("endpoint tidak dikenal"));
            }
        } catch (Throwable t) {
            logger.warning("Request " + call.method + " " + call.path + " gagal: " + t);
            try {
                call.json(500, error("internal error"));
            } catch (IOException ignored) {
                // response already partially written
            }
        }
        return call.keepAlive();
    }

    /** Read-only endpoints only accept GET/HEAD (and OPTIONS, handled earlier). */
    private boolean requireRead(HttpCall call) throws IOException {
        if ("GET".equals(call.method) || "HEAD".equals(call.method)) return true;
        call.respond(405, "application/json; charset=utf-8",
                error("method tidak didukung — gunakan GET").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Map.of("Allow", "GET, HEAD, OPTIONS"));
        return false;
    }

    /** Browser gets the HTML documentation page, API clients get the JSON index. */
    private void serveDocs(HttpCall call) throws IOException {
        boolean docs = api.docsEnabled();
        boolean html = docs && (call.path.startsWith("/docs") || wantsHtml(call));
        if (!html) {
            if (call.path.startsWith("/docs")) {
                call.json(404, error("dokumentasi dinonaktifkan (docs.enabled: false)"));
                return;
            }
            call.json(200, api.indexJson());
            return;
        }
        String base = baseUrl(call);
        String ws = base.startsWith("https://") ? "wss://" + base.substring(8)
                : "ws://" + base.substring(7);
        call.respond(200, "text/html; charset=utf-8",
                api.docsHtml(base, ws).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static boolean wantsHtml(HttpCall call) {
        String accept = call.header("accept").toLowerCase(Locale.ROOT);
        if (accept.contains("text/html")) return true;
        String format = call.query("format").toLowerCase(Locale.ROOT);
        return format.equals("html") || format.equals("docs");
    }

    private String baseUrl(HttpCall call) {
        String host = call.header("host");
        if (host == null || host.isBlank()) host = bind + ":" + server.port();
        return "http://" + host;
    }

    private void handleWebSocket(HttpCall call) throws IOException {
        if (!"GET".equals(call.method)) {
            call.json(405, error("gunakan GET"));
            return;
        }
        if (!authorized(call)) {
            call.json(401, error("token tidak valid"));
            return;
        }
        if (!call.isWebSocketUpgrade()) {
            call.json(426, error("butuh header Upgrade: websocket"));
            return;
        }
        WsClient client;
        try {
            client = WsClient.upgrade(call, server::releaseConnection);
        } catch (WsClient.WsHandshakeException e) {
            logger.fine("Handshake WS ditolak dari " + call.remoteAddress() + ": " + e.getMessage());
            call.respond(e.status, "application/json; charset=utf-8",
                    error(e.getMessage()).getBytes(java.nio.charset.StandardCharsets.UTF_8), e.headers);
            return;
        } catch (IOException e) {
            logger.warning("Handshake WS gagal dari " + call.remoteAddress() + ": " + e.getMessage());
            call.json(400, error("handshake gagal"));
            return;
        }
        if (hub.add(client)) {
            JsonObject hello = new JsonObject();
            hello.addProperty("type", "hello");
            JsonObject data = new JsonObject();
            data.addProperty("plugin", "WaMC");
            data.addProperty("version", api.apiVersion());
            hello.add("data", data);
            client.send(hello.toString());
        }
    }

    private boolean authorized(HttpCall call) {
        String token = Auth.stripBearer(call.header("authorization"));
        if (token.isEmpty()) token = call.header("x-wamc-token");
        if (token.isEmpty() && allowQueryToken) token = call.query("token");
        return auth.verify(token);
    }

    private boolean rateLimited(HttpCall call) {
        String ip = "?";
        try {
            if (call.socket.getInetAddress() != null) {
                ip = call.socket.getInetAddress().getHostAddress();
            }
        } catch (Exception ignored) {
            // keep "?"
        }
        return !rateLimiter.allow(ip);
    }

    /** Normalise the request into a flat field map (JSON body, form body or query). */
    private Map<String, String> fields(HttpCall call) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.putAll(call.query);
        fields.putAll(call.form);

        String body = call.bodyText();
        String contentType = call.header("content-type").toLowerCase(Locale.ROOT);
        if (!body.isBlank()) {
            if (contentType.contains("json") || body.trim().startsWith("{")) {
                try {
                    JsonElement element = JsonParser.parseString(body);
                    if (element != null && element.isJsonObject()) {
                        JsonObject object = element.getAsJsonObject();
                        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                            JsonElement value = entry.getValue();
                            if (value == null || value.isJsonNull()) continue;
                            fields.put(entry.getKey(),
                                    value.isJsonPrimitive() ? value.getAsString() : value.toString());
                        }
                    }
                } catch (Exception e) {
                    logger.fine("Body JSON tidak valid: " + e.getMessage());
                }
            } else if (!fields.containsKey("message")) {
                fields.put("message", body);
            }
        }

        alias(fields, "message", "text", "body", "msg", "content");
        alias(fields, "sender", "from", "senderId", "number", "phone");
        alias(fields, "senderName", "fromName", "pushName", "name", "displayName");
        alias(fields, "chatId", "chat", "groupId", "group", "to");
        alias(fields, "chatName", "groupName", "subject", "chatTitle");
        return fields;
    }

    private static void alias(Map<String, String> fields, String target, String... sources) {
        if (fields.containsKey(target) && !fields.get(target).isEmpty()) return;
        for (String source : sources) {
            String value = fields.get(source);
            if (value != null && !value.isEmpty()) {
                fields.put(target, value);
                return;
            }
        }
    }

    private static String error(String message) {
        JsonObject object = new JsonObject();
        object.addProperty("ok", false);
        object.addProperty("error", message);
        return object.toString();
    }
}