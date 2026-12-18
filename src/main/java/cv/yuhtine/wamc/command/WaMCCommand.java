package cv.yuhtine.wamc.command;

import cv.yuhtine.wamc.WaMCPlugin;
import cv.yuhtine.wamc.bridge.McFormat;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** {@code /wamc} command tree: status, reload, token, test, help. */
public final class WaMCCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of("status", "reload", "token", "test", "help");

    private final WaMCPlugin plugin;

    public WaMCCommand(WaMCPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("wamc.admin")) {
            reply(sender, "&cKamu tidak punya izin.", Map.of());
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help" -> help(sender);
            case "status" -> status(sender);
            case "reload" -> {
                plugin.reloadAll();
                reply(sender, "&aKonfigurasi dimuat ulang.", Map.of());
            }
            case "token" -> token(sender, args);
            case "test" -> test(sender, args);
            default -> usage(sender);
        }
        return true;
    }

    private void help(CommandSender sender) {
        usage(sender);
        reply(sender, "&7/&fwamc status &7— status server, token, WS clients", Map.of());
        reply(sender, "&7/&fwamc reload &7— muat ulang config.yml", Map.of());
        reply(sender, "&7/&fwamc token &7— tampilkan token API", Map.of());
        reply(sender, "&7/&fwamc token regenerate &7— buat token baru", Map.of());
        reply(sender, "&7/&fwamc test [teks] &7— simulasi pesan WhatsApp masuk", Map.of());
    }

    private void usage(CommandSender sender) {
        reply(sender, "&7/&fwamc &7[&fstatus&7|&freload&7|&ftoken&7|&ftest&7|&fhelp&7]", Map.of());
    }

    private void status(CommandSender sender) {
        var cfg = plugin.config();
        reply(sender, "&7WaMC &f" + plugin.apiVersion() + " &7— &f" + (plugin.serverRunning()
                ? "&aaktif" : "&cberhenti") + " &7di &f" + cfg.bind + ":" + cfg.port, Map.of());
        reply(sender, "&7WS clients: &f" + plugin.wsClients() + "&7/&f" + cfg.maxWsClients
                + " &7· players: &f" + Bukkit.getOnlinePlayers().size()
                + " &7· events: &f" + (plugin.eventLog() == null ? 0 : plugin.eventLog().size()), Map.of());
        reply(sender, "&7mc-to-wa: " + (cfg.mcToWaEnabled ? "&aon" : "&coff")
                + " &7· wa-to-mc: " + (cfg.waToMcEnabled ? "&aon" : "&coff"), Map.of());
        reply(sender, "&7PlaceholderAPI: " + (cv.yuhtine.wamc.bridge.PapiHook.available()
                ? "&aaktif &7(wa-to-mc)" : "&7tidak terpasang"), Map.of());
        reply(sender, "&7Token: &f/wamc token &7(auth.secret)", Map.of());
        reply(sender, "&7Endpoint: &f/health&7, &f/webhook&7, &f/api/v1/*&7, &f/ws&7, &f/pack.zip", Map.of());
    }

    private void token(CommandSender sender, String[] args) {
        if (args.length > 1 && args[1].equalsIgnoreCase("regenerate")) {
            String token = plugin.regenerateToken();
            reply(sender, "&aToken baru dibuat: &f" + token, Map.of());
            reply(sender, "&7Simpan di klien Baileys: &fAuthorization: Bearer " + token, Map.of());
            return;
        }
        String token = plugin.token();
        reply(sender, "&7Token API: &f" + token, Map.of());
        reply(sender, "&7Header: &fAuthorization: Bearer &7… &8| &fX-WaMC-Token: &7… &8| &f?token=", Map.of());
    }

    private void test(CommandSender sender, String[] args) {
        if (args.length < 2) {
            reply(sender, "&cGunakan: &f/wamc test &7[teks]", Map.of());
            return;
        }
        String message = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("message", message);
        fields.put("sender", "628000000000");
        fields.put("senderName", sender.getName());
        fields.put("chatName", "Ingame Chat");
        fields.put("chatId", "120363000000000000@g.us");
        plugin.messageJson(fields);
        reply(sender, "&aPesan tes dikirim ke chat (seperti dari WhatsApp).", Map.of());
    }

    private void reply(CommandSender sender, String text, Map<String, String> placeholders) {
        Component component = McFormat.component(plugin.config().prefix() + text, placeholders);
        Runnable task = () -> sender.sendMessage(component);
        if (Bukkit.getServer().isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return filter(SUBCOMMANDS, args[0]);
        if (args.length == 2 && args[0].equalsIgnoreCase("token")) {
            return filter(List.of("regenerate"), args[1]);
        }
        return List.of();
    }

    private List<String> filter(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) out.add(option);
        }
        return out;
    }
}