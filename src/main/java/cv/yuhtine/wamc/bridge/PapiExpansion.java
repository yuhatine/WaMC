package cv.yuhtine.wamc.bridge;

import org.bukkit.OfflinePlayer;

import java.lang.reflect.Method;

/**
 * PAPI-specific implementation, isolated so it is only class-loaded when PlaceholderAPI
 * is installed. The call itself uses reflection, which keeps the plugin free of any
 * compile-time or runtime dependency on PlaceholderAPI.
 */
public final class PapiExpansion {

    private final Method setPlaceholders;

    public PapiExpansion() throws Exception {
        Class<?> api = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
        this.setPlaceholders = api.getMethod("setPlaceholders", OfflinePlayer.class, String.class);
    }

    public String expand(OfflinePlayer player, String text) {
        try {
            Object result = setPlaceholders.invoke(null, player, text);
            return result instanceof String ? (String) result : text;
        } catch (Throwable t) {
            return text;
        }
    }
}