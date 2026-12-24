package cv.yuhtine.wamc;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cv.yuhtine.wamc.bridge.EventBus;
import cv.yuhtine.wamc.bridge.EventLog;
import cv.yuhtine.wamc.bridge.McBridge;
import cv.yuhtine.wamc.bridge.OutboundWebhook;
import cv.yuhtine.wamc.bridge.McFormat;
import cv.yuhtine.wamc.command.WaMCCommand;
import cv.yuhtine.wamc.config.WaMCConfig;
import cv.yuhtine.wamc.core.Auth;
import cv.yuhtine.wamc.core.HttpServer;
import cv.yuhtine.wamc.core.Router;
import cv.yuhtine.wamc.core.WsClient;
import cv.yuhtine.wamc.core.WsHub;
import cv.yuhtine.wamc.mc.ChatRenderer;
import cv.yuhtine.wamc.mc.LogoTracker;
import cv.yuhtine.wamc.pack.LogoPack;
import cv.yuhtine.wamc.util.Text;
import cv.yuhtine.wamc.web.DocsPage;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * WaMC — Webhook / REST / WebSocket server for the WhatsApp &lt;-&gt; Minecraft bridge.
 *
 * <p>The plugin no longer talks to WhatsApp by itself: it only exposes the three transports
 * (HTTP webhook, REST, WebSocket) so an external Baileys process can hook up and do the
 * WhatsApp side with its own update cadence. Everything here is non-blocking and bounded.
 */
public final class WaMCPlugin extends JavaPlugin implements Router.Api {

    private static final String API_VERSION = "1.1.1";

    private volatile WaMCConfig config;
    private Auth auth;
    private HttpServer http;
    private WsHub hub;
    private Router router;
    private EventBus bus;
    private EventLog eventLog;
    private OutboundWebhook outbound;
    private ChatRenderer chat;
    private LogoTracker logoTracker;
    private LogoPack logoPack;
    private McBridge mcBridge;
    private DocsPage docsPage;
    private byte[] logoBytes = new byte[0];
    private final long startedAt = System.currentTimeMillis();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = new WaMCConfig(getConfig());

        eventLog = new EventLog(config.eventLogSize);
        outbound = new OutboundWebhook();
        auth = new Auth(new File(getDataFolder(), "auth.secret").toPath());
        auth.load();
        outbound.configure(webhookUrl(config), auth.token());

        docsPage = new DocsPage();
        loadLogoBytes();

        http = new HttpServer(config.bind, config.port, config.maxConnections,
                call -> router.handle(call), getLogger());
        hub = new WsHub(http, config.maxWsClients);
        router = new Router(auth, http, hub, this, getLogger(), config.bind);
        router.setAllowQueryToken(config.allowQueryToken);
        router.setRateLimit(config.rateLimitRequests, config.rateLimitWindowMs);

        logoTracker = new LogoTracker(this);
        chat = new ChatRenderer(this, logoTracker);
        bus = new EventBus(hub, eventLog, outbound, getServer().getName());

        buildLogoPack();

        try {
            http.start();
        } catch (Throwable t) {
            getLogger().severe("Gagal memulai server HTTP di " + config.bind + ":" + config.port
                    + " — " + Text.error(t));
        }

        getServer().getPluginManager().registerEvents(logoTracker, this);
        mcBridge = new McBridge(this, bus);
        getServer().getPluginManager().registerEvents(mcBridge, this);
        hub.onMessage(this::wsText);

        PluginCommand command = getCommand("wamc");
        if (command != null) {
            WaMCCommand handler = new WaMCCommand(this);
            command.setExecutor(handler);
            command.setTabCompleter(handler);
        }

        getLogger().info("WaMC " + API_VERSION + " aktif — Webhook/REST di http://"
                + config.bind + ":" + config.port + ", WS di /ws");
        getLogger().info("Token API tersimpan di " + new File(getDataFolder(), "auth.secret").getName()
                + " (lihat /wamc token)");

        // Fire the server_start event once the world is actually accepting players.
        getServer().getScheduler().runTaskLater(this, this::publishServerStart, 40L);
    }

    @Override
    public void onDisable() {
        if (bus != null && config != null && config.mcToWaEnabled) {
            JsonObject data = new JsonObject();
            data.addProperty("players", getServer().getOnlinePlayers().size());
            data.addProperty("reason", "shutdown");
            data.addProperty("uptime", (System.currentTimeMillis() - startedAt) / 1000L);
            data.addProperty("formatted", McFormat.text(config.stopFormat, eventPlaceholders()));
            bus.publish("server_stop", data);
            try {
                Thread.sleep(250);   // let the WS writer drain
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (hub != null) hub.shutdown();
        if (http != null) http.stop();
        if (outbound != null) outbound.shutdown();
        getLogger().info("WaMC dimatikan.");
    }

    // ------------------------------------------------------------------ config

    public WaMCConfig config() {
        return config;
    }

    /** Re-read config.yml, the token file, the webhook URL and the resource pack. */
    public void reloadAll() {
        String oldBind = config.bind;
        int oldPort = config.port;

        reloadConfig();
        config = new WaMCConfig(getConfig());
        auth.load();
        outbound.configure(webhookUrl(config), auth.token());
        router.setAllowQueryToken(config.allowQueryToken);
        router.setRateLimit(config.rateLimitRequests, config.rateLimitWindowMs);
        buildLogoPack();

        if (oldPort != config.port || !oldBind.equals(config.bind)) {
            getLogger().warning("server.bind/server.port berubah — restart server diperlukan "
                    + "agar listener pindah ke " + config.bind + ":" + config.port);
        }
    }

    @Override
    public String apiVersion() {
        return API_VERSION;
    }

    public String token() {
        return auth == null ? "" : auth.token();
    }

    public String regenerateToken() {
        String regenerated = auth.regenerate();
        outbound.configure(config.outboundWebhookUrl, regenerated);
        return regenerated;
    }

    public boolean serverRunning() {
        return http != null && http.isRunning();
    }

    public int wsClients() {
        return hub == null ? 0 : hub.size();
    }

    public EventLog eventLog() {
        return eventLog;
    }

    public WsHub hub() {
        return hub;
    }

    public HttpServer httpServer() {
        return http;
    }

    public ChatRenderer chatRenderer() {
        return chat;
    }

    public EventBus eventBus() {
        return bus;
    }

    // ------------------------------------------------------------------ logo pack

    private void buildLogoPack() {
        if (logoPack == null) logoPack = new LogoPack();
        if (!config.logoEnabled) return;

        String url = config.resourcePackUrl();
        if (url.isEmpty()) {
            logoPack.setWarning("logo.url / server.public-host kosong");
            getLogger().warning("Resource pack logo tidak dikirim (logo.url / server.public-host "
                    + "kosong). Chat pakai fallback '" + config.logoFallback + "'.");
            return;
        }
        try {
            logoPack.build("logo.png", getDataFolder(), config.packFormat,
                    config.supportedMin, config.supportedMax, url);
            if (router != null) router.setResourcePack(logoPack.bytes());
            getLogger().info("Resource pack logo siap: " + url + " (" + logoPack.bytes().length
                    + " byte, sha1 " + Text.truncate(logoPack.sha1Hex(), 12) + "…)");
        } catch (Throwable t) {
            logoPack.setWarning(Text.error(t));
            getLogger().warning("Gagal membuat resource pack logo: " + Text.error(t));
        }
    }

    private void loadLogoBytes() {
        try (java.io.InputStream in = getResource("logo.png")) {
            logoBytes = in == null ? new byte[0] : in.readAllBytes();
        } catch (Throwable t) {
            logoBytes = new byte[0];
        }
    }

    public void applyResourcePack(Player player) {
        if (!config.logoEnabled || !config.logoResourcePack) return;
        if (logoPack == null || !logoPack.isBuilt()) return;
        getServer().getScheduler().runTask(this, () -> {
            try {
                player.setResourcePack(logoPack.url(), logoPack.sha1Bytes(), config.logoPrompt, false);
            } catch (Throwable t) {
                getLogger().fine("setResourcePack gagal: " + Text.error(t));
            }
        });
    }

    // ------------------------------------------------------------------ bridge actions

    /** The outbound webhook is part of mc-to-wa: it is disabled together with it. */
    private static String webhookUrl(WaMCConfig cfg) {
        return cfg.mcToWaEnabled ? cfg.outboundWebhookUrl : "";
    }

    private void publishServerStart() {
        if (bus == null || config == null || !config.mcToWaEnabled) return;
        JsonObject data = new JsonObject();
        data.addProperty("players", getServer().getOnlinePlayers().size());
        data.addProperty("version", API_VERSION);
        data.addProperty("port", config.port);
        data.addProperty("formatted", McFormat.text(config.startFormat, eventPlaceholders()));
        bus.publish("server_start", data);
    }

    private Map<String, String> eventPlaceholders() {
        Map<String, String> placeholders = new LinkedHashMap<>();
        placeholders.put("server", getServer().getName());
        placeholders.put("players", String.valueOf(getServer().getOnlinePlayers().size()));
        placeholders.put("version", API_VERSION);
        placeholders.put("port", String.valueOf(config.port));
        placeholders.put("time", Text.now());
        return placeholders;
    }

    /** WebSocket inbound: {@code ping}, {@code message}. */
    public void wsText(WsClient client, String text) {
        try {
            JsonObject object = JsonParser.parseString(text).getAsJsonObject();
            String type = object.has("type") ? object.get("type").getAsString() : "";
            switch (type) {
                case "ping" -> {
                    JsonObject pong = new JsonObject();
                    pong.addProperty("type", "pong");
                    pong.addProperty("time", System.currentTimeMillis());
                    client.send(pong.toString());
                }
                case "message", "chat" -> {
                    Map<String, String> fields = new LinkedHashMap<>();
                    JsonObject source = object.has("data") && object.get("data").isJsonObject()
                            ? object.getAsJsonObject("data") : object;
                    for (Map.Entry<String, com.google.gson.JsonElement> entry : source.entrySet()) {
                        com.google.gson.JsonElement value = entry.getValue();
                        if (value == null || value.isJsonNull()) continue;
                        fields.put(entry.getKey(),
                                value.isJsonPrimitive() ? value.getAsString() : value.toString());
                    }
                    client.send(messageJson(fields));
                }
                default -> {
                    JsonObject error = new JsonObject();
                    error.addProperty("ok", false);
                    error.addProperty("error", "tipe tidak dikenal: " + type);
                    client.send(error.toString());
                }
            }
        } catch (Throwable t) {
            JsonObject error = new JsonObject();
            error.addProperty("ok", false);
            error.addProperty("error", Text.error(t));
            client.send(error.toString());
        }
    }

    // ------------------------------------------------------------------ Router.Api

    @Override
    public boolean docsEnabled() {
        return config != null && config.docsEnabled;
    }

    @Override
    public String docsHtml(String baseUrl, String wsUrl) {
        if (docsPage == null) return "";
        return docsPage.render(API_VERSION, baseUrl, wsUrl, config.bind, String.valueOf(config.port));
    }

    @Override
    public byte[] logoBytes() {
        return logoBytes == null ? new byte[0] : logoBytes;
    }

    @Override
    public String indexJson() {
        JsonObject root = new JsonObject();
        root.addProperty("ok", true);
        root.addProperty("plugin", "WaMC");
        root.addProperty("version", API_VERSION);
        JsonArray endpoints = new JsonArray();
        endpoints.add("GET  /health");
        endpoints.add("GET  /pack.zip        (resource pack logo, publik)");
        endpoints.add("POST /webhook         (WhatsApp -> Minecraft)");
        endpoints.add("POST /api/v1/message  (WhatsApp -> Minecraft, REST)");
        endpoints.add("POST /api/v1/broadcast");
        endpoints.add("GET  /api/v1/status");
        endpoints.add("GET  /api/v1/players");
        endpoints.add("GET  /api/v1/events?limit=25");
        endpoints.add("GET  /ws              (event stream: chat, player_join, player_quit, advancement, player_death, server_start, server_stop)");
        root.add("endpoints", endpoints);
        root.addProperty("auth", "header Authorization: Bearer <token> | X-WaMC-Token: <token> | ?token=");
        return root.toString();
    }

    @Override
    public String healthJson() {
        JsonObject root = new JsonObject();
        root.addProperty("ok", true);
        root.addProperty("plugin", "WaMC");
        root.addProperty("version", API_VERSION);
        root.addProperty("uptime", (System.currentTimeMillis() - startedAt) / 1000L);
        return root.toString();
    }

    @Override
    public String statusJson() {
        WaMCConfig cfg = config;
        JsonObject root = new JsonObject();
        root.addProperty("ok", true);
        root.addProperty("plugin", "WaMC");
        root.addProperty("version", API_VERSION);
        root.addProperty("uptime", (System.currentTimeMillis() - startedAt) / 1000L);
        root.addProperty("server_name", getServer().getName());
        root.addProperty("server_version", getServer().getVersion());
        root.addProperty("bind", cfg.bind);
        root.addProperty("port", cfg.port);
        root.addProperty("http_running", serverRunning());
        root.addProperty("connections", http == null ? 0 : http.connections());
        root.addProperty("ws_clients", wsClients());
        root.addProperty("players", getServer().getOnlinePlayers().size());
        root.addProperty("events_logged", eventLog == null ? 0 : eventLog.size());
        root.addProperty("mc_to_wa", cfg.mcToWaEnabled);
        root.addProperty("wa_to_mc", cfg.waToMcEnabled);
        root.addProperty("outbound_webhook", outbound != null && outbound.enabled());
        root.addProperty("logo_pack", logoPack != null && logoPack.isBuilt());
        root.addProperty("logo_pack_loaded_players", logoTracker == null ? 0 : logoTracker.loadedCount());
        if (logoPack != null && !logoPack.sha1Hex().isEmpty()) {
            root.addProperty("logo_pack_sha1", logoPack.sha1Hex());
        }
        if (logoPack != null && !logoPack.warning().isEmpty()) {
            root.addProperty("logo_pack_warning", logoPack.warning());
        }
        root.addProperty("auth_file", "plugins/WaMC/auth.secret");
        root.addProperty("ws_clients_max", cfg.maxWsClients);
        root.addProperty("placeholderapi", cv.yuhtine.wamc.bridge.PapiHook.available());
        root.addProperty("respect_chat_plugins", cfg.respectChatPlugins);
        root.addProperty("docs_enabled", cfg.docsEnabled);
        root.addProperty("allow_query_token", cfg.allowQueryToken);
        root.addProperty("rate_limit", cfg.rateLimitRequests + "/" + cfg.rateLimitWindowMs + "ms");

        JsonObject formats = new JsonObject();
        formats.addProperty("chat", cfg.chatFormat);
        formats.addProperty("join", cfg.joinFormat);
        formats.addProperty("quit", cfg.quitFormat);
        formats.addProperty("first_join", cfg.firstJoinFormat);
        formats.addProperty("advancement", cfg.advancementFormat);
        formats.addProperty("death", cfg.deathFormat);
        formats.addProperty("server_start", cfg.startFormat);
        formats.addProperty("server_stop", cfg.stopFormat);
        root.add("mc_to_wa_formats", formats);
        root.addProperty("wa_to_mc_format", cfg.waChatFormat);
        root.addProperty("wa_to_mc_group_format", cfg.waGroupFormat);

        if (mcBridge != null) {
            JsonObject counters = new JsonObject();
            counters.addProperty("chat_events", mcBridge.chatEvents());
            counters.addProperty("chat_cancelled", mcBridge.chatCancelled());
            counters.addProperty("chat_published", mcBridge.chatPublished());
            root.add("counters", counters);
        }
        return root.toString();
    }

    @Override
    public String playersJson() {
        JsonObject root = new JsonObject();
        root.addProperty("ok", true);
        JsonArray players = new JsonArray();
        for (Player player : getServer().getOnlinePlayers()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", player.getName());
            entry.addProperty("uuid", player.getUniqueId().toString());
            entry.addProperty("world", player.getWorld().getName());
            entry.addProperty("first_time", false);
            players.add(entry);
        }
        root.add("players", players);
        root.addProperty("count", players.size());
        return root.toString();
    }

    @Override
    public String eventsJson(int limit) {
        return eventLog == null ? "{\"ok\":true,\"count\":0,\"events\":[]}" : eventLog.toJson(limit);
    }

    @Override
    public String broadcastJson(String raw) {
        if (!config.waToMcEnabled) return errorJson("wa-to-mc dinonaktifkan");
        String message = Text.clean(raw, config.keepNewlines);
        if (message.isBlank()) return errorJson("field 'message' kosong");

        Map<String, String> placeholders = new LinkedHashMap<>();
        placeholders.put("server", getServer().getName());
        placeholders.put("time", Text.now());
        placeholders.put("online", String.valueOf(getServer().getOnlinePlayers().size()));
        int delivered = chat.broadcastPlain(message, placeholders);

        JsonObject result = new JsonObject();
        result.addProperty("ok", true);
        result.addProperty("delivered", delivered);
        return result.toString();
    }

    @Override
    public String messageJson(Map<String, String> fields) {
        WaMCConfig cfg = config;
        if (!cfg.waToMcEnabled) return errorJson("wa-to-mc dinonaktifkan");

        String message = Text.clean(fields.getOrDefault("message", ""), cfg.keepNewlines);
        if (message.isBlank()) return errorJson("field 'message' kosong");
        if (cfg.maxLength > 0 && message.length() > cfg.maxLength) {
            message = Text.truncate(message, cfg.maxLength);
        }

        String senderId = fields.getOrDefault("sender", "");
        String sender = fields.getOrDefault("senderName", "");
        if (sender.isBlank()) sender = senderId.isBlank() ? "WhatsApp" : senderId;

        String chatId = fields.getOrDefault("chatId", "");
        String chatName = fields.getOrDefault("chatName", "");
        boolean group = !chatName.isBlank()
                || chatId.endsWith("@g.us")
                || "true".equalsIgnoreCase(fields.getOrDefault("isGroup", ""));

        Map<String, String> placeholders = new LinkedHashMap<>();
        placeholders.put("sender", sender);
        placeholders.put("sender_id", senderId);
        placeholders.put("chat", chatName.isBlank() ? (chatId.isBlank() ? sender : chatId) : chatName);
        placeholders.put("chat_id", chatId);
        placeholders.put("message", message);
        placeholders.put("type", fields.getOrDefault("type", "text"));
        placeholders.put("time", Text.now());
        placeholders.put("server", getServer().getName());

        String template = group ? cfg.waGroupFormat : cfg.waChatFormat;
        int delivered = chat.broadcast(template, placeholders);

        JsonObject result = new JsonObject();
        result.addProperty("ok", true);
        result.addProperty("delivered", delivered);
        result.addProperty("group", group);
        return result.toString();
    }

    private static String errorJson(String message) {
        JsonObject object = new JsonObject();
        object.addProperty("ok", false);
        object.addProperty("error", message);
        return object.toString();
    }
}