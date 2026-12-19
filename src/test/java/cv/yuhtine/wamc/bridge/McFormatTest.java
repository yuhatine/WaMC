package cv.yuhtine.wamc.bridge;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McFormatTest {

    private String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void convertsLegacyCodes() {
        assertEquals("<#55FF55>halo <#AAAAAA>dunia", McFormat.convert("&ahalo &7dunia"));
        assertEquals("<bold>tebal", McFormat.convert("&ltebal"));
        assertEquals("<reset>baru", McFormat.convert("&rbaru"));
        assertEquals("<#FFFFFF>putih", McFormat.convert("§fputih"));
    }

    @Test
    void convertsTraditionalHexFormats() {
        assertEquals("<#FFAA00>X", McFormat.convert("&#FFAA00X"));
        assertEquals("<#FFAA00>X", McFormat.convert("&x&F&F&A&A&0&0X"));
        assertEquals("<green>hijau", McFormat.convert("<green>hijau"));
    }

    @Test
    void rendersTemplateWithEscapedValues() {
        Component component = McFormat.component("&f{sender}&7: &f{message}",
                Map.of("sender", "Steve", "message", "halo dunia"));
        assertEquals("Steve: halo dunia", plain(component));
    }

    @Test
    void messageContentCannotInjectFormatting() {
        Component component = McFormat.component("&f{sender}&7: &f{message}",
                Map.of("sender", "<red>Budi", "message", "<red>jatuh</red> &7&6bisa juga"));
        // Nilai berisi tag tampil sebagai teks literal (tidak ada warna yang diterapkan).
        assertEquals("<red>Budi: <red>jatuh</red> &7&6bisa juga", plain(component));
    }

    @Test
    void outOfBandFormatIsSentVerbatimForWhatsApp() {
        String rendered = McFormat.text("*<{player}>*: {message}",
                Map.of("player", "antonmaratob11", "message", "tes123"));
        assertEquals("*<antonmaratob11>*: tes123", rendered);
    }

    @Test
    void renderAppliesPlaceholdersAfterConversion() {
        String rendered = McFormat.render("&a{sender}: {message}", Map.of("sender", "Budi", "message", "hi"));
        assertEquals("<#55FF55>Budi: hi", rendered);
    }

    @Test
    void componentFallsBackToPlainTextOnUnparseableTemplate() {
        Component component = McFormat.parse("<bukan tag yang valid");
        assertTrue(plain(component).contains("bukan tag"));
    }
}