package cv.yuhtine.wamc.util;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextTest {

    @Test
    void cleanStripsControlCharactersAndCollapsesSpaces() {
        assertEquals("halo dunia !", Text.clean("halo\r\n  dunia\t!", false));
        assertEquals("halo dunia!", Text.clean("halo   dunia!", false));
        assertEquals("baris satu\nbaris dua", Text.clean("baris satu\nbaris dua", true));
        assertEquals("", Text.clean(null, false));
        assertEquals("", Text.clean("   ", false));
    }

    @Test
    void splitPrefersWordBoundaries() {
        List<String> parts = Text.split("a b c d e f g h", 7);
        assertEquals(List.of("a b c d", "e f g h"), parts);
        assertEquals(List.of("pendek"), Text.split("pendek", 100));
        assertEquals(List.of(), Text.split("", 10));
        assertEquals(List.of(), Text.split(null, 10));
        assertEquals(List.of("tanpa spasi yang sangat panjang sekali"),
                Text.split("tanpa spasi yang sangat panjang sekali", 0));
    }

    @Test
    void truncateAddsEllipsis() {
        assertEquals("abc", Text.truncate("abc", 10));
        assertEquals("ab...", Text.truncate("abcdef", 2));
        assertEquals("", Text.truncate(null, 10));
    }

    @Test
    void placeholdersReplaceEveryKey() {
        assertEquals("Halo Budi, 5 pemain online", Text.placeholders(
                "Halo {name}, {count} pemain online",
                Map.of("name", "Budi", "count", "5")));
        assertEquals("nilai hilang:", Text.placeholders("nilai {x}:", Map.of("x", "hilang")));
        assertEquals("nilai {x}:", Text.placeholders("nilai {x}:", Map.of()), "placeholder tak dikenal dibiarkan");
    }

    @Test
    void errorWalksToRootCause() {
        RuntimeException root = new RuntimeException("penyebab asli");
        Exception wrapper = new IllegalStateException("wrapper", root);
        assertEquals("RuntimeException: penyebab asli", Text.error(wrapper));
        assertEquals("unknown", Text.error(null));
        assertTrue(Text.error(new RuntimeException()).contains("RuntimeException"));
    }

    @Test
    void queryParsesEncodedPairs() {
        Map<String, String> parsed = Text.query("a=1&b=halo+dunia&c=x%20y&d");
        assertEquals("1", parsed.get("a"));
        assertEquals("halo dunia", parsed.get("b"));
        assertEquals("x y", parsed.get("c"));
        assertEquals("", parsed.get("d"));
    }
}