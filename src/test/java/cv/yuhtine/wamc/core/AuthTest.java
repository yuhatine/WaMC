package cv.yuhtine.wamc.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthTest {

    @Test
    void generatesAndPersistsTokenOnFirstLoad(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("auth.secret");
        Auth auth = new Auth(file);
        assertTrue(auth.isEmpty());

        auth.load();
        assertFalse(auth.isEmpty());
        assertTrue(Files.exists(file));
        assertEquals(auth.token(), Files.readString(file).trim());
        assertTrue(auth.token().length() >= 36);
    }

    @Test
    void loadsExistingTokenFromFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("auth.secret");
        Files.writeString(file, "token-dari-file\n");

        Auth auth = new Auth(file);
        auth.load();
        assertEquals("token-dari-file", auth.token());
        assertTrue(auth.verify("token-dari-file"));
    }

    @Test
    void verifyRejectsNullEmptyAndWrongTokens(@TempDir Path dir) {
        Auth auth = new Auth(dir.resolve("auth.secret"));
        auth.load();

        assertFalse(auth.verify(null));
        assertFalse(auth.verify(""));
        assertFalse(auth.verify("   "));
        assertFalse(auth.verify("salah"));
        assertFalse(auth.verify(auth.token() + "x"));
        assertTrue(auth.verify(auth.token()));
        assertTrue(auth.verify("  " + auth.token() + "  "));
    }

    @Test
    void regenerateReplacesTokenAndFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("auth.secret");
        Auth auth = new Auth(file);
        auth.load();
        String first = auth.token();

        String second = auth.regenerate();
        assertNotEquals(first, second);
        assertEquals(second, auth.token());
        assertEquals(second, Files.readString(file).trim());
        assertFalse(auth.verify(first));
        assertTrue(auth.verify(second));
    }

    @Test
    void stripBearerHandlesPrefixCaseInsensitively() {
        assertEquals("abc", Auth.stripBearer("Bearer abc"));
        assertEquals("abc", Auth.stripBearer("bearer abc"));
        assertEquals("abc", Auth.stripBearer("  abc "));
        assertEquals("", Auth.stripBearer(null));
    }
}