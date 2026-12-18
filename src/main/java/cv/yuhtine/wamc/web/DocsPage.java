package cv.yuhtine.wamc.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Renders the built-in documentation page served at {@code /} and {@code /docs}. */
public final class DocsPage {

    private final String template;

    public DocsPage() {
        String loaded;
        try (InputStream in = DocsPage.class.getClassLoader().getResourceAsStream("web/docs.html")) {
            loaded = in == null ? fallback() : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            loaded = fallback();
        }
        this.template = loaded;
    }

    public String render(String version, String baseUrl, String wsUrl, String bind, String port) {
        return template
                .replace("%VERSION%", version)
                .replace("%BASE_URL%", baseUrl)
                .replace("%BASE_URL_WS%", wsUrl)
                .replace("%HOST%", hostOf(baseUrl))
                .replace("%PORT%", port)
                .replace("%BIND%", bind);
    }

    public boolean isFallback() {
        return template.equals(fallback());
    }

    private static String hostOf(String baseUrl) {
        String withoutScheme = baseUrl.startsWith("http://") ? baseUrl.substring(7) : baseUrl;
        int slash = withoutScheme.indexOf('/');
        if (slash >= 0) withoutScheme = withoutScheme.substring(0, slash);
        return withoutScheme;
    }

    private static String fallback() {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>WaMC</title></head>"
                + "<body style=\"font-family:monospace;background:#1a1a1a;color:#e8e8e8\">"
                + "<h1>WaMC</h1><p>Halaman dokumentasi tidak tersedia. Lihat README plugin "
                + "atau buka <code>/health</code>.</p></body></html>";
    }
}