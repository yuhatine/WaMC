package cv.yuhtine.wamc.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Text helpers shared by the formatter and the command layer. */
public final class Text {

    private Text() {}

    /** Replace every {@code {key}} occurrence with its value. */
    public static String placeholders(String template, Map<String, String> values) {
        if (template == null) return "";
        String out = template;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String value = entry.getValue() == null ? "" : entry.getValue();
            out = out.replace("{" + entry.getKey() + "}", value);
        }
        return out;
    }

    /** Strip control characters (keeps newlines unless {@code keepNewlines} is false). */
    public static String clean(String input, boolean keepNewlines) {
        if (input == null) return "";
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '\n' -> sb.append(keepNewlines ? '\n' : ' ');
                case '\r' -> { /* dropped */ }
                case '\t' -> sb.append(' ');
                default -> {
                    if (c >= 0x20 && c != 0x7f) sb.append(c);
                }
            }
        }
        String out = sb.toString();
        StringBuilder collapsed = new StringBuilder(out.length());
        boolean lastSpace = false;
        for (char c : out.toCharArray()) {
            if (c == ' ') {
                if (lastSpace) continue;
                lastSpace = true;
            } else {
                lastSpace = false;
            }
            collapsed.append(c);
        }
        return collapsed.toString().trim();
    }

    public static String truncate(String input, int max) {
        if (input == null) return "";
        if (max <= 0 || input.length() <= max) return input;
        return input.substring(0, max) + "...";
    }

    /** Current local time as HH:mm. */
    public static String now() {
        return java.time.LocalTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
    }

    /** Short message for an exception chain (root cause first). */
    public static String error(Throwable throwable) {
        if (throwable == null) return "unknown";
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String message = root.getMessage();
        String type = root.getClass().getSimpleName();
        return message == null || message.isBlank() ? type : type + ": " + message;
    }

    /** URL-decode a single query/form value (percent + plus handling). */
    public static String urlDecode(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }

    /** Parse {@code a=1&b=2} into a map. */
    public static Map<String, String> query(String raw) {
        java.util.LinkedHashMap<String, String> out = new java.util.LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(urlDecode(key), urlDecode(value));
        }
        return out;
    }

    /** Split into chunks of at most {@code max} characters on word boundaries. */
    public static List<String> split(String input, int max) {
        List<String> parts = new ArrayList<>();
        if (input == null || input.isEmpty()) return parts;
        if (max <= 0 || input.length() <= max) {
            parts.add(input);
            return parts;
        }
        String remaining = input;
        while (remaining.length() > max) {
            int cut = remaining.lastIndexOf(' ', max);
            if (cut < max / 2) cut = max;
            parts.add(remaining.substring(0, cut).trim());
            remaining = remaining.substring(cut).trim();
        }
        if (!remaining.isEmpty()) parts.add(remaining);
        return parts;
    }
}