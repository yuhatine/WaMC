package cv.yuhtine.wamc.bridge;

import com.google.gson.JsonObject;
import cv.yuhtine.wamc.WaMCPlugin;
import cv.yuhtine.wamc.util.Text;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minecraft -&gt; bridge side of the bridge: player chat, joins (first and repeat),
 * advancements, deaths (with the actual kill cause) and server start/stop.
 */
public final class McBridge implements Listener {

    private final WaMCPlugin plugin;
    private final EventBus bus;
    private final AtomicLong chatEvents = new AtomicLong();
    private final AtomicLong chatCancelled = new AtomicLong();
    private final AtomicLong chatPublished = new AtomicLong();

    public McBridge(WaMCPlugin plugin, EventBus bus) {
        this.plugin = plugin;
        this.bus = bus;
    }

    public long chatEvents() { return chatEvents.get(); }
    public long chatCancelled() { return chatCancelled.get(); }
    public long chatPublished() { return chatPublished.get(); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncChatEvent event) {
        chatEvents.incrementAndGet();
        boolean cancelled = event.isCancelled();
        if (cancelled) {
            chatCancelled.incrementAndGet();
            // DiscordSRV-style: many chat plugins cancel the event and re-broadcast it
            // themselves, so by default we still relay what the player actually said.
            if (plugin.config().respectChatPlugins) {
                plugin.getLogger().fine("AsyncChatEvent dibatalkan plugin lain — dihormati "
                        + "(mc-to-wa.respect-chat-plugins=true)");
                return;
            }
        }
        if (!plugin.config().mcToWaEnabled) return;
        Player player = event.getPlayer();
        String message = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (message.isBlank()) return;

        Map<String, String> placeholders = base(player);
        placeholders.put("message", message);

        JsonObject data = playerData(player);
        data.addProperty("message", message);
        data.addProperty("formatted", McFormat.text(plugin.config().chatFormat, placeholders));
        data.addProperty("cancelled", cancelled);
        bus.publish("chat", data);
        chatPublished.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        boolean first = !player.hasPlayedBefore();

        Map<String, String> placeholders = base(player);
        String format = first ? plugin.config().firstJoinFormat : plugin.config().joinFormat;

        if (plugin.config().mcToWaEnabled) {
            JsonObject data = playerData(player);
            data.addProperty("first_time", first);
            data.addProperty("formatted", McFormat.text(format, placeholders));
            bus.publish("player_join", data);
        }
        // The logo resource pack is a plugin feature, independent of the bridge direction.
        plugin.applyResourcePack(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (!plugin.config().mcToWaEnabled) return;
        Player player = event.getPlayer();
        Map<String, String> placeholders = base(player);
        JsonObject data = playerData(player);
        data.addProperty("formatted", McFormat.text(plugin.config().quitFormat, placeholders));
        bus.publish("player_quit", data);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        if (!plugin.config().mcToWaEnabled) return;
        var advancement = event.getAdvancement();
        if (advancement.getDisplay() == null) return;
        String key = advancement.getKey().getKey();
        if (key.startsWith("recipes/")) return;

        String title = advancementTitle(advancement);
        Player player = event.getPlayer();

        Map<String, String> placeholders = base(player);
        placeholders.put("advancement", title);

        JsonObject data = playerData(player);
        data.addProperty("advancement", title);
        data.addProperty("advancement_key", advancement.getKey().toString());
        data.addProperty("formatted", McFormat.text(plugin.config().advancementFormat, placeholders));
        bus.publish("advancement", data);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (!plugin.config().mcToWaEnabled) return;
        Player player = event.getEntity();
        String deathMessage = event.deathMessage() == null
                ? player.getName() + " meninggal"
                : PlainTextComponentSerializer.plainText().serialize(event.deathMessage());
        String cause = killCause(player);
        String killer = player.getKiller() == null ? "" : player.getKiller().getName();

        Map<String, String> placeholders = base(player);
        placeholders.put("message", deathMessage);
        placeholders.put("cause", cause);
        placeholders.put("killer", killer);

        JsonObject data = playerData(player);
        data.addProperty("message", deathMessage);
        data.addProperty("cause", cause);
        data.addProperty("killer", killer);
        data.addProperty("formatted", McFormat.text(plugin.config().deathFormat, placeholders));
        bus.publish("player_death", data);
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, String> base(Player player) {
        Map<String, String> placeholders = new LinkedHashMap<>();
        placeholders.put("player", player.getName());
        placeholders.put("uuid", player.getUniqueId().toString());
        placeholders.put("world", player.getWorld().getName());
        placeholders.put("server", bus.serverName());
        placeholders.put("time", Text.now());
        placeholders.put("online", String.valueOf(plugin.getServer().getOnlinePlayers().size()));
        return placeholders;
    }

    private JsonObject playerData(Player player) {
        JsonObject data = new JsonObject();
        data.addProperty("player", player.getName());
        data.addProperty("uuid", player.getUniqueId().toString());
        data.addProperty("world", player.getWorld().getName());
        return data;
    }

    /** Plain text title; falls back to a prettified key when the title is translatable. */
    static String advancementTitle(org.bukkit.advancement.Advancement advancement) {
        String title = PlainTextComponentSerializer.plainText()
                .serialize(advancement.getDisplay().title());
        if (title.startsWith("advancements.") || title.contains("advancement.")) {
            return prettify(advancement.getKey().getKey());
        }
        return title;
    }

    static String prettify(String raw) {
        String value = raw.substring(raw.lastIndexOf('/') + 1);
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (String word : value.split("[_\\-]")) {
            if (word.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.isEmpty() ? raw : out.toString();
    }

    static String killCause(Player player) {
        EntityDamageEvent damage = player.getLastDamageCause();
        if (damage == null) return "tidak diketahui";

        if (damage instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof Player killer) {
                return "dibunuh " + killer.getName();
            }
            if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
                if (shooter instanceof Player shooterPlayer) return "ditembak " + shooterPlayer.getName();
                return "ditembak " + prettify(shooter.getType().name());
            }
            if (damager != null) return "diserang " + prettify(damager.getType().name());
        }

        return causeName(damage.getCause());
    }

    private static final Map<String, String> CAUSES = Map.ofEntries(
            Map.entry("FALL", "jatuh"),
            Map.entry("VOID", "jatuh ke void"),
            Map.entry("LAVA", "terbakar di lava"),
            Map.entry("FIRE", "terbakar"),
            Map.entry("FIRE_TICK", "terbakar"),
            Map.entry("DROWNING", "tenggelam"),
            Map.entry("SUFFOCATION", "sesak napas"),
            Map.entry("STARVATION", "kelaparan"),
            Map.entry("POISON", "keracunan"),
            Map.entry("WITHER", "layu"),
            Map.entry("LIGHTNING", "tersambar petir"),
            Map.entry("ENTITY_EXPLOSION", "ledakan"),
            Map.entry("BLOCK_EXPLOSION", "ledakan"),
            Map.entry("MAGIC", "sihir"),
            Map.entry("FALLING_BLOCK", "tertimpa blok jatuh"),
            Map.entry("CONTACT", "terkena kaktus/duri"),
            Map.entry("DRAGON_BREATH", "napas naga"),
            Map.entry("HOT_FLOOR", "menginjak magma"),
            Map.entry("FLY_INTO_WALL", "menabrak dinding"),
            Map.entry("FREEZE", "kedinginan"),
            Map.entry("SONIC_BOOM", "sonic boom"),
            Map.entry("WORLD_BORDER", "batas dunia"),
            Map.entry("CRAMMING", "berdesakan"),
            Map.entry("CUSTOM", "dibunuh"),
            Map.entry("KILL", "dibunuh"),
            Map.entry("SUICIDE", "mengakhiri hidup"),
            Map.entry("PROJECTILE", "tertembak"),
            Map.entry("THORNS", "terkena duri"),
            Map.entry("DRYOUT", "kekeringan"));

    static String causeName(EntityDamageEvent.DamageCause cause) {
        String mapped = CAUSES.get(cause.name());
        if (mapped != null) return mapped;
        return cause.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}