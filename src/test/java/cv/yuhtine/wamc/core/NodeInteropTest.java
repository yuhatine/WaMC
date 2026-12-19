package cv.yuhtine.wamc.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Real Node.js client against the real server: WebSocket handshake, ping/pong, message
 * round-trip, authenticated webhook POST and a 401 check without a token.
 * Skipped automatically when {@code node} is not installed.
 */
class NodeInteropTest {

    private static boolean nodeAvailable() {
        try {
            Process process = new ProcessBuilder("node", "--version").start();
            process.waitFor(5, TimeUnit.SECONDS);
            return process.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    void nodeClientCanDriveTheApiOverWebSocketAndRest() throws Exception {
        assumeTrue(nodeAvailable(), "node tidak terpasang — test interop dilewati");

        try (TestServer s = new TestServer()) {
            // Node's built-in WebSocket cannot send custom headers, so use the query token
            // for this test (which also proves the opt-in flag works end-to-end).
            s.router.setAllowQueryToken(true);

            Process process = new ProcessBuilder(
                    "node", "src/test/node/client.mjs", String.valueOf(s.port), s.token)
                    .directory(Path.of("").toAbsolutePath().toFile())
                    .redirectErrorStream(true)
                    .start();

            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "node client timeout:\n" + output);
            int exit = process.exitValue();
            assumeTrue(exit != 3, "Node tidak mendukung WebSocket global: " + output);

            assertEquals(0, exit, "node client gagal:\n" + output);
            assertTrue(output.contains("OPEN"), output);
            assertTrue(output.contains("\"type\":\"pong\""), output);
            assertTrue(output.contains("halo dari node"), output);
            assertTrue(output.contains("WEBHOOK 200"), output);
            assertTrue(output.contains("NOAUTH 401"), output);
            assertTrue(s.api.receivedMessages.contains("dari node"), output);
        }
    }
}