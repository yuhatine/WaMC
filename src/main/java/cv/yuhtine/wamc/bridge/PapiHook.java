package cv.yuhtine.wamc.bridge;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;

/**
 * PlaceholderAPI bridge.
 *
 * <p>PAPI is optional: the real call lives in {@link PapiExpansion}, which is only
 * class-loaded when the PlaceholderAPI plugin is present (and is called through
 * reflection). A missing PlaceholderAPI can therefore never break startup or rendering.
 */
public final class PapiHook {

    private static final Holder HOLDER = create();

    private PapiHook() {}

    public static boolean available() {
        return HOLDER != null;
    }

    /**
     * Expand {@code %placeholder%} syntax for one player (or the console when
     * {@code player} is {@code null}); returns the input on any failure.
     */
    public static String expand(Player player, String text) {
        if (HOLDER == null || text == null || text.isEmpty()) return text;
        try {
            Object result = HOLDER.method.invoke(HOLDER.target, player, text);
            return result instanceof String ? (String) result : text;
        } catch (Throwable t) {
            return text;
        }
    }

    private static Holder create() {
        try {
            if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) return null;
            Class<?> impl = Class.forName("cv.yuhtine.wamc.bridge.PapiExpansion");
            Object target = impl.getDeclaredConstructor().newInstance();
            Method method = impl.getMethod("expand", OfflinePlayer.class, String.class);
            return new Holder(target, method);
        } catch (Throwable t) {
            return null;
        }
    }

    private record Holder(Object target, Method method) {}
}