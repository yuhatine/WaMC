package cv.yuhtine.wamc.mc;

import cv.yuhtine.wamc.WaMCPlugin;
import cv.yuhtine.wamc.bridge.McFormat;
import cv.yuhtine.wamc.bridge.PapiHook;
import cv.yuhtine.wamc.util.Text;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;

/**
 * Delivers WA -&gt; MC lines. The WhatsApp logo prefix is fixed:
 * {@code &7[<logo>&7]} and can never be replaced by config or by message content.
 * Players without the logo resource pack see the text fallback instead.
 */
public final class ChatRenderer {

    public static final Key LOGO_FONT = Key.key("wamc", "logo");
    private static final String GLYPH = "\uE000";

    private final WaMCPlugin plugin;
    private final LogoTracker tracker;

    public ChatRenderer(WaMCPlugin plugin, LogoTracker tracker) {
        this.plugin = plugin;
        this.tracker = tracker;
    }

    /**
     * Broadcast a WA -&gt; MC message. Returns how many players received it.
     *
     * <p>PlaceholderAPI is expanded per player on the main thread, <b>before</b> the
     * message text is substituted, so a WhatsApp sender can never inject placeholders.
     */
    public int broadcast(String template, Map<String, String> placeholders) {
        String converted = McFormat.convert(template);
        Map<String, String> escaped = McFormat.escapePlaceholders(placeholders);
        int[] delivered = { 0 };
        runSync(() -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(prefix(player).append(Component.text(" "))
                        .append(body(player, converted, escaped)));
                delivered[0]++;
            }
            if (plugin.config().broadcastConsole) {
                Bukkit.getConsoleSender().sendMessage(
                        Component.text("[" + plugin.config().logoFallback + "] ", NamedTextColor.GRAY)
                                .append(body(null, converted, escaped)));
            }
        });
        return delivered[0];
    }

    private Component body(Player player, String convertedTemplate, Map<String, String> escaped) {
        String resolved = plugin.config().waPlaceholderApi
                ? PapiHook.expand(player, convertedTemplate)
                : convertedTemplate;
        return McFormat.parse(Text.placeholders(resolved, escaped));
    }

    public void send(Player player, Component component) {
        if (player == null) return;
        runSync(() -> player.sendMessage(component));
    }

    /** Plain broadcast without the WhatsApp prefix (used by the REST broadcast endpoint). */
    public int broadcastPlain(String template, Map<String, String> placeholders) {
        String converted = McFormat.convert(template);
        Map<String, String> escaped = McFormat.escapePlaceholders(placeholders);
        int[] delivered = { 0 };
        runSync(() -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(body(player, converted, escaped));
                delivered[0]++;
            }
            if (plugin.config().broadcastConsole) {
                Bukkit.getConsoleSender().sendMessage(body(null, converted, escaped));
            }
        });
        return delivered[0];
    }

    /** The immutable {@code &7[logo&7]} prefix. */
    public Component prefix(Player player) {
        if (tracker.isLoaded(player)) {
            return Component.text("[", NamedTextColor.GRAY)
                    .append(Component.text(GLYPH).font(LOGO_FONT))
                    .append(Component.text("]", NamedTextColor.GRAY));
        }
        return Component.text("[" + plugin.config().logoFallback + "]", NamedTextColor.GRAY);
    }

    /** Used by /wamc test so admins can preview the exact formatting (with PAPI). */
    public void preview(Player player, String template, Map<String, String> placeholders) {
        String converted = McFormat.convert(template);
        Map<String, String> escaped = McFormat.escapePlaceholders(placeholders);
        send(player, prefix(player).append(Component.text(" ")).append(body(player, converted, escaped)));
    }

    public void runSync(Runnable task) {
        if (Bukkit.getServer().isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}