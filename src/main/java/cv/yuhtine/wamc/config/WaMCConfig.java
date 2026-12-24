package cv.yuhtine.wamc.config;

import org.bukkit.configuration.file.FileConfiguration;

/** Immutable snapshot of config.yml (rebuilt on /wamc reload). */
public final class WaMCConfig {

    private final FileConfiguration cfg;

    // server
    public final String bind;
    public final int port;
    public final int maxConnections;
    public final int maxWsClients;
    public final String publicHost;
    /**
     * Allow {@code ?token=} in the URL. Off by default: URLs leak secrets through logs,
     * history and referrers, so header auth ({@code Authorization}/{@code X-WaMC-Token})
     * is preferred.
     */
    public final boolean allowQueryToken;
    public final int rateLimitRequests;
    public final long rateLimitWindowMs;
    /** Serve the HTML documentation page at "/" and "/docs". */
    public final boolean docsEnabled;

    // mc -> wa
    public final boolean mcToWaEnabled;
    public final String outboundWebhookUrl;
    public final boolean respectChatPlugins;
    public final String chatFormat;
    public final String joinFormat;
    public final String quitFormat;
    public final String firstJoinFormat;
    public final String advancementFormat;
    public final String deathFormat;
    public final String startFormat;
    public final String stopFormat;

    // wa -> mc
    public final boolean waToMcEnabled;
    public final String waChatFormat;
    public final String waGroupFormat;
    public final boolean keepNewlines;
    public final int maxLength;
    public final boolean broadcastConsole;
    public final boolean waPlaceholderApi;

    // logo
    public final boolean logoEnabled;
    public final boolean logoResourcePack;
    public final boolean logoLogPacks;
    public final String logoFallback;
    public final String logoPrompt;
    public final String logoUrl;
    public final int packFormat;
    public final int supportedMin;
    public final int supportedMax;

    // misc
    public final int eventLogSize;

    public WaMCConfig(FileConfiguration cfg) {
        this.cfg = cfg;

        bind = str("server.bind", "0.0.0.0");
        port = clamp(cfg.getInt("server.port", 8891), 1, 65535);
        maxConnections = clamp(cfg.getInt("server.max-connections", 256), 8, 4096);
        maxWsClients = clamp(cfg.getInt("server.max-ws-clients", 64), 1, 512);
        publicHost = str("server.public-host", "").trim();
        allowQueryToken = cfg.getBoolean("auth.allow-query-token", false);
        rateLimitRequests = clamp(cfg.getInt("server.rate-limit.requests", 240), 1, 100_000);
        rateLimitWindowMs = Math.max(1000L, cfg.getLong("server.rate-limit.window-seconds", 10L) * 1000L);
        docsEnabled = cfg.getBoolean("docs.enabled", true);

        mcToWaEnabled = cfg.getBoolean("mc-to-wa.enabled", true);
        outboundWebhookUrl = str("mc-to-wa.webhook-url", "").trim();
        respectChatPlugins = cfg.getBoolean("mc-to-wa.respect-chat-plugins", false);
        chatFormat = str("mc-to-wa.chat", "*{player}*: {message}");
        joinFormat = str("mc-to-wa.join", "*{player}* bergabung ke server");
        quitFormat = str("mc-to-wa.quit", "*{player}* keluar dari server");
        firstJoinFormat = str("mc-to-wa.first-join", "*{player}* baru pertama kali bermain di server");
        advancementFormat = str("mc-to-wa.advancement", "*{player}* mendapatkan advancement *{advancement}*");
        deathFormat = str("mc-to-wa.death", "*{player}* mati: {message} ({cause})");
        startFormat = str("mc-to-wa.server-start", "Server *{server}* menyala");
        stopFormat = str("mc-to-wa.server-stop", "Server *{server}* dimatikan");

        waToMcEnabled = cfg.getBoolean("wa-to-mc.enabled", true);
        waChatFormat = str("wa-to-mc.chat", "&f{sender}&7: &f{message}");
        waGroupFormat = str("wa-to-mc.group-chat", "&7[{chat}] &f{sender}&7: &f{message}");
        keepNewlines = cfg.getBoolean("wa-to-mc.keep-newlines", false);
        maxLength = clamp(cfg.getInt("wa-to-mc.max-length", 240), 0, 4000);
        broadcastConsole = cfg.getBoolean("wa-to-mc.broadcast-console", true);
        waPlaceholderApi = cfg.getBoolean("wa-to-mc.placeholderapi", true);

        logoEnabled = cfg.getBoolean("logo.enabled", true);
        logoResourcePack = cfg.getBoolean("logo.resource-pack", true);
        logoLogPacks = cfg.getBoolean("logo.log-pack-status", true);
        logoFallback = str("logo.fallback-text", "WA");
        logoPrompt = str("logo.prompt", "WaMC menambahkan logo WhatsApp di chat");
        logoUrl = str("logo.url", "").trim();
        packFormat = clamp(cfg.getInt("logo.pack-format", 22), 1, 9999);
        supportedMin = clamp(cfg.getInt("logo.supported-min", 15), 1, 9999);
        supportedMax = clamp(cfg.getInt("logo.supported-max", 999), 1, 99999);

        eventLogSize = clamp(cfg.getInt("events.log-size", 200), 10, 5000);
    }

    /** Effective resource pack URL, or empty when it cannot be built. */
    public String resourcePackUrl() {
        if (!logoUrl.isEmpty()) return logoUrl;
        if (publicHost.isEmpty()) return "";
        String host = publicHost.trim();
        String base;
        if (host.startsWith("http://") || host.startsWith("https://")) {
            base = host;
        } else {
            base = "http://" + host + ":" + port;
        }
        return base.endsWith("/") ? base + "pack.zip" : base + "/pack.zip";
    }

    public String prefix() {
        return str("messages.prefix", "&7[&bWaMC&7] &r");
    }

    public String message(String key, String fallback) {
        return str("messages." + key, fallback);
    }

    private String str(String path, String fallback) {
        String value = cfg.getString(path);
        return value == null ? fallback : value;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public String modeSummary() {
        return "port=" + port + ", bind=" + bind + ", mc-to-wa=" + mcToWaEnabled
                + ", wa-to-mc=" + waToMcEnabled + ", logo=" + logoEnabled;
    }
}