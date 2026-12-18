package cv.yuhtine.wamc.bridge;

import cv.yuhtine.wamc.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Format message renderer.
 *
 * <p>Supports MiniMessage ({@code <green>}, {@code <#RRGGBB>}), legacy codes
 * ({@code &amp;a}, {@code §c}), traditional hex ({@code &amp;#RRGGBB}, {@code &amp;x&amp;R&amp;R&amp;G&amp;G&amp;B&amp;B})
 * — everything is normalised into MiniMessage before parsing, so all four syntaxes can be
 * mixed freely in one template.
 *
 * <p>Placeholders are substituted <b>after</b> conversion, with user values escaped, so a
 * player or a WhatsApp sender can never inject formatting.
 */
public final class McFormat {

    private static final Map<Character, String> COLORS = new HashMap<>();
    private static final Map<Character, String> STYLES = new HashMap<>();

    static {
        COLORS.put('0', "<#000000>");
        COLORS.put('1', "<#0000AA>");
        COLORS.put('2', "<#00AA00>");
        COLORS.put('3', "<#00AAAA>");
        COLORS.put('4', "<#AA0000>");
        COLORS.put('5', "<#AA00AA>");
        COLORS.put('6', "<#FFAA00>");
        COLORS.put('7', "<#AAAAAA>");
        COLORS.put('8', "<#555555>");
        COLORS.put('9', "<#5555FF>");
        COLORS.put('a', "<#55FF55>");
        COLORS.put('b', "<#55FFFF>");
        COLORS.put('c', "<#FF5555>");
        COLORS.put('d', "<#FF55FF>");
        COLORS.put('e', "<#FFFF55>");
        COLORS.put('f', "<#FFFFFF>");

        STYLES.put('k', "<obfuscated>");
        STYLES.put('l', "<bold>");
        STYLES.put('m', "<strikethrough>");
        STYLES.put('n', "<underlined>");
        STYLES.put('o', "<italic>");
        STYLES.put('r', "<reset>");
    }

    private McFormat() {}

    /** Render a template with placeholders into an Adventure component. */
    public static Component component(String template, Map<String, String> placeholders) {
        return parse(render(template, placeholders));
    }

    /** Parse an already-rendered template (no placeholders applied). */
    public static Component parse(String rendered) {
        try {
            return MiniMessage.miniMessage().deserialize(rendered);
        } catch (Exception e) {
            return Component.text(rendered == null ? "" : rendered);
        }
    }

    /**
     * Escape every value so message content can never inject formatting.
     * Call this once, before any per-player placeholder expansion.
     */
    public static Map<String, String> escapePlaceholders(Map<String, String> placeholders) {
        if (placeholders == null) return Map.of();
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            String value = entry.getValue() == null ? "" : entry.getValue();
            out.put(entry.getKey(), MiniMessage.miniMessage().escapeTags(value));
        }
        return out;
    }

    /**
     * Render a template into plain text for external consumers (WhatsApp / webhook).
     *
     * <p>No MiniMessage parsing happens here on purpose: the result goes to WhatsApp, so
     * the admin's template must be sent verbatim (a {@code *<{player}>*} style format must
     * not be reinterpreted as Minecraft markup).
     */
    public static String text(String template, Map<String, String> placeholders) {
        if (template == null) return "";
        return Text.placeholders(template, escape(placeholders));
    }

    public static String render(String template, Map<String, String> placeholders) {
        if (template == null) return "";
        return Text.placeholders(convert(template), escape(placeholders));
    }

    private static Map<String, String> escape(Map<String, String> placeholders) {
        return escapePlaceholders(placeholders);
    }

    /** Convert legacy {@code &}/{@code §} codes and traditional hex into MiniMessage. */
    public static String convert(String input) {
        if (input == null || input.isEmpty()) return "";
        StringBuilder out = new StringBuilder(input.length() + 32);
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c != '&' && c != '§') {
                out.append(c);
                i++;
                continue;
            }
            if (i + 1 >= input.length()) {
                out.append(c);
                break;
            }
            char next = input.charAt(i + 1);

            // &#RRGGBB
            if (next == '#' && i + 8 <= input.length()) {
                String hex = input.substring(i + 2, i + 8);
                if (isHex(hex)) {
                    out.append("<#").append(hex.toUpperCase(Locale.ROOT)).append('>');
                    i += 8;
                    continue;
                }
            }
            // &x&R&R&G&G&B&B (traditional)
            if (next == 'x' && i + 14 <= input.length() && hexSequence(input, i + 2, 12)) {
                StringBuilder hex = new StringBuilder(6);
                for (int k = i + 2; k < i + 14; k += 2) hex.append(input.charAt(k + 1));
                out.append("<#").append(hex.toString().toUpperCase(Locale.ROOT)).append('>');
                i += 14;
                continue;
            }

            char key = Character.toLowerCase(next);
            String color = COLORS.get(key);
            if (color != null) {
                out.append(color);
                i += 2;
                continue;
            }
            String style = STYLES.get(key);
            if (style != null) {
                out.append(style);
                i += 2;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean isHex(String value) {
        if (value.length() != 6) return false;
        for (int i = 0; i < value.length(); i++) {
            if (Character.digit(value.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    /** Checks {@code &amp;R&amp;R&amp;G&amp;G&amp;B&amp;B} style repeated colour codes. */
    private static boolean hexSequence(String input, int start, int length) {
        if (start + length > input.length()) return false;
        for (int k = 0; k < length; k += 2) {
            if (input.charAt(start + k) != '&') return false;
            if (Character.digit(input.charAt(start + k + 1), 16) < 0) return false;
        }
        return true;
    }
}