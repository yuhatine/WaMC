package cv.yuhtine.wamc.pack;

import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the client resource pack that adds the WhatsApp logo as a chat glyph.
 *
 * <p>Chat components cannot render images — the only way to show a PNG in chat is a bitmap
 * font glyph, which has to be delivered to the client in a resource pack. The pack is built
 * once at startup from {@code logo.png} in the plugin folder (extracted from the jar on
 * first run, replaceable by the admin) and served from the plugin's own HTTP server.
 */
public final class LogoPack {

    private static final int GLYPH = 0xE000;
    private static final int IMAGE_SIZE = 32;
    private static final int GLYPH_HEIGHT = 9;
    private static final int GLYPH_ASCENT = 8;

    private byte[] zip = new byte[0];
    private byte[] sha1 = new byte[20];
    private String sha1Hex = "";
    private String url = "";
    private String warning = "";

    public void build(String logoResourcePath, java.io.File dataFolder, int packFormat,
                      int supportedMin, int supportedMax, String configuredUrl) throws Exception {
        java.io.File logoFile = new java.io.File(dataFolder, "logo.png");
        if (!logoFile.isFile()) {
            InputStream in = LogoPack.class.getClassLoader().getResourceAsStream(logoResourcePath);
            if (in == null) throw new IOException("resource " + logoResourcePath + " tidak ditemukan");
            try (in) {
                Files.copy(in, logoFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }

        BufferedImage source = ImageIO.read(logoFile);
        if (source == null) throw new IOException("logo.png tidak bisa dibaca sebagai gambar");

        BufferedImage resized = new BufferedImage(IMAGE_SIZE, IMAGE_SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = resized.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(source, 0, 0, IMAGE_SIZE, IMAGE_SIZE, null);
        } finally {
            graphics.dispose();
        }

        JsonObject meta = new JsonObject();
        JsonObject pack = new JsonObject();
        pack.addProperty("pack_format", packFormat);
        JsonObject supported = new JsonObject();
        supported.addProperty("min_inclusive", supportedMin);
        supported.addProperty("max_inclusive", supportedMax);
        pack.add("supported_formats", supported);
        pack.addProperty("description", "WaMC - logo WhatsApp di chat Minecraft");
        meta.add("pack", pack);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream(64 * 1024);
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            entry(zip, "pack.mcmeta", meta.toString().getBytes(StandardCharsets.UTF_8));
            entry(zip, "assets/wamc/font/logo.json", fontJson().getBytes(StandardCharsets.UTF_8));
            byte[] png = png(resized);
            entry(zip, "assets/wamc/textures/font/logo.png", png);
        }
        this.zip = buffer.toByteArray();
        this.sha1 = MessageDigest.getInstance("SHA-1").digest(this.zip);
        this.sha1Hex = toHex(this.sha1);
        this.url = configuredUrl == null ? "" : configuredUrl.trim();
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private static String fontJson() {
        return "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"wamc:font/logo.png\","
                + "\"ascent\":" + GLYPH_ASCENT + ",\"height\":" + GLYPH_HEIGHT
                + ",\"chars\":[\"\\uE000\"]}]}";
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    public byte[] bytes() {
        return zip;
    }

    public boolean isBuilt() {
        return zip.length > 0 && !url.isEmpty();
    }

    /** SHA-1 as raw bytes (client expects this), for {@code setResourcePack}. */
    public byte[] sha1Bytes() {
        return sha1;
    }

    public String sha1Hex() {
        return sha1Hex;
    }

    public String url() {
        return url;
    }

    public void setWarning(String warning) {
        this.warning = warning == null ? "" : warning;
    }

    public String warning() {
        return warning;
    }
}