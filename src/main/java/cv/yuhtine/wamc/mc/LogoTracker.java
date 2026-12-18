package cv.yuhtine.wamc.mc;

import cv.yuhtine.wamc.WaMCPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Remembers which players actually loaded the logo resource pack. */
public final class LogoTracker implements Listener {

    private final WaMCPlugin plugin;
    private final java.util.Set<UUID> loaded = ConcurrentHashMap.newKeySet();

    public LogoTracker(WaMCPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isLoaded(Player player) {
        if (!plugin.config().logoEnabled) return false;
        if (!plugin.config().logoResourcePack) return false;
        return player != null && loaded.contains(player.getUniqueId());
    }

    @EventHandler
    public void onPackStatus(PlayerResourcePackStatusEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (event.getStatus() == PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED) {
            loaded.add(id);
            if (plugin.config().logoLogPacks) {
                plugin.getLogger().info("Logo pack aktif untuk " + event.getPlayer().getName());
            }
        } else if (event.getStatus() == PlayerResourcePackStatusEvent.Status.DECLINED
                || event.getStatus() == PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD
                || event.getStatus() == PlayerResourcePackStatusEvent.Status.INVALID_URL
                || event.getStatus() == PlayerResourcePackStatusEvent.Status.FAILED_RELOAD) {
            loaded.remove(id);
            if (plugin.config().logoLogPacks) {
                plugin.getLogger().info("Logo pack tidak dimuat (" + event.getStatus()
                        + ") untuk " + event.getPlayer().getName());
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        loaded.remove(event.getPlayer().getUniqueId());
    }

    public int loadedCount() {
        return loaded.size();
    }
}