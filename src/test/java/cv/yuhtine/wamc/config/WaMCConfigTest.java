package cv.yuhtine.wamc.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaMCConfigTest {

    @Test
    void defaultsAreSecureAndSensible() {
        WaMCConfig cfg = new WaMCConfig(new YamlConfiguration());

        assertFalse(cfg.allowQueryToken, "token lewat query string harus nonaktif secara default");
        assertEquals("0.0.0.0", cfg.bind);
        assertEquals(8891, cfg.port);
        assertEquals(256, cfg.maxConnections);
        assertEquals(64, cfg.maxWsClients);
        assertEquals(240, cfg.rateLimitRequests);
        assertEquals(10_000L, cfg.rateLimitWindowMs);
        assertTrue(cfg.docsEnabled);
        assertTrue(cfg.mcToWaEnabled);
        assertTrue(cfg.waToMcEnabled);
        assertFalse(cfg.respectChatPlugins);
        assertTrue(cfg.waPlaceholderApi);
        assertTrue(cfg.logoEnabled);
        assertTrue(cfg.logoResourcePack);
        assertEquals("*{player}*: {message}", cfg.chatFormat);
        assertEquals("*{player}* bergabung ke server", cfg.joinFormat);
        assertEquals("*{player}* keluar dari server", cfg.quitFormat);
        assertEquals("&f{sender}&7: &f{message}", cfg.waChatFormat);
    }

    @Test
    void parsesOverridesFromYaml() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("""
                server:
                  bind: "127.0.0.1"
                  port: 9000
                  rate-limit:
                    requests: 10
                    window-seconds: 3
                  public-host: "mc.example.com"
                auth:
                  allow-query-token: true
                docs:
                  enabled: false
                mc-to-wa:
                  enabled: false
                  respect-chat-plugins: true
                  chat: "*<{player}>*: {message}"
                  quit: "*<{player}>* pergi"
                wa-to-mc:
                  enabled: false
                  chat: "&f{sender} &7» &f{message}"
                  placeholderapi: false
                logo:
                  enabled: true
                  url: "https://mc.example.com/pack.zip"
                """);

        WaMCConfig cfg = new WaMCConfig(yaml);

        assertEquals("127.0.0.1", cfg.bind);
        assertEquals(9000, cfg.port);
        assertEquals(10, cfg.rateLimitRequests);
        assertEquals(3_000L, cfg.rateLimitWindowMs);
        assertTrue(cfg.allowQueryToken);
        assertFalse(cfg.docsEnabled);
        assertFalse(cfg.mcToWaEnabled);
        assertTrue(cfg.respectChatPlugins);
        assertEquals("*<{player}>*: {message}", cfg.chatFormat);
        assertEquals("*<{player}>* pergi", cfg.quitFormat);
        assertFalse(cfg.waToMcEnabled);
        assertEquals("&f{sender} &7» &f{message}", cfg.waChatFormat);
        assertFalse(cfg.waPlaceholderApi);
        assertEquals("https://mc.example.com/pack.zip", cfg.resourcePackUrl());
    }

    @Test
    void resourcePackUrlFallsBackToPublicHostAndPort() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("""
                server:
                  port: 8891
                  public-host: "play.example.com"
                """);
        WaMCConfig cfg = new WaMCConfig(yaml);
        assertEquals("http://play.example.com:8891/pack.zip", cfg.resourcePackUrl());
    }

    @Test
    void resourcePackUrlIsEmptyWithoutPublicHost() {
        WaMCConfig cfg = new WaMCConfig(new YamlConfiguration());
        assertEquals("", cfg.resourcePackUrl());
    }
}