package cv.yuhtine.wamc.core;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end HTTP protocol, routing and authentication tests against a real socket. */
class HttpApiTest {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private HttpResponse<String> send(TestServer s, String method, String path, String body, String... headers)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(s.baseUrl() + path))
                .timeout(Duration.ofSeconds(5));
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        for (int i = 0; i + 1 < headers.length; i += 2) builder.header(headers[i], headers[i + 1]);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(TestServer s, String path, String... headers) throws Exception {
        return send(s, "GET", path, null, headers);
    }

    private HttpResponse<String> post(TestServer s, String path, String body, String... headers) throws Exception {
        return send(s, "POST", path, body, headers);
    }

    @Test
    void publicEndpointsWorkWithoutToken() throws Exception {
        try (TestServer s = new TestServer()) {
            assertEquals(200, get(s, "/health").statusCode());
            assertEquals(200, get(s, "/").statusCode());
            assertTrue(get(s, "/health").body().contains("\"ok\":true"));
        }
    }

    @Test
    void unknownPathReturns404() throws Exception {
        try (TestServer s = new TestServer()) {
            assertEquals(404, get(s, "/does-not-exist").statusCode());
        }
    }

    @Test
    void wrongMethodReturns405() throws Exception {
        try (TestServer s = new TestServer()) {
            assertEquals(405, post(s, "/health", "").statusCode());
            // Auth dicek dulu: tanpa token dijawab 401, dengan token method-nya yang ditolak.
            assertEquals(401, get(s, "/webhook").statusCode());
            assertEquals(405, get(s, "/webhook", "X-WaMC-Token", s.token).statusCode());
        }
    }

    @Test
    void statusRequiresTokenAndAcceptsBothHeaders() throws Exception {
        try (TestServer s = new TestServer()) {
            assertEquals(401, get(s, "/api/v1/status").statusCode());
            assertEquals(401, get(s, "/api/v1/status", "Authorization", "Bearer salah").statusCode());
            assertEquals(200, get(s, "/api/v1/status", "Authorization", "Bearer " + s.token).statusCode());
            assertEquals(200, get(s, "/api/v1/status", "X-WaMC-Token", s.token).statusCode());
            assertEquals(200, get(s, "/api/v1/status", "authorization", "bearer " + s.token).statusCode());
        }
    }

    @Test
    void queryTokenIsRejectedByDefaultAndCanBeEnabled() throws Exception {
        try (TestServer s = new TestServer()) {
            assertEquals(401, get(s, "/api/v1/status?token=" + s.token).statusCode());

            s.router.setAllowQueryToken(true);
            assertEquals(200, get(s, "/api/v1/status?token=" + s.token).statusCode());
            assertEquals(401, get(s, "/api/v1/status?token=salah").statusCode());
        }
    }

    @Test
    void webhookAcceptsJsonAndAliases() throws Exception {
        try (TestServer s = new TestServer()) {
            HttpResponse<String> response = post(s, "/webhook",
                    "{\"sender\":\"628123\",\"senderName\":\"Budi\",\"message\":\"halo dunia\"}",
                    "Content-Type", "application/json", "X-WaMC-Token", s.token);
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("\"ok\":true"));
            assertEquals("halo dunia", s.api.receivedMessages.get(0));

            // Aliases: "text" is accepted for "message"
            post(s, "/api/v1/message", "{\"text\":\"dari alias\"}",
                    "Content-Type", "application/json", "Authorization", "Bearer " + s.token);
            assertEquals("dari alias", s.api.receivedMessages.get(1));
        }
    }

    @Test
    void webhookRejectsMissingMessage() throws Exception {
        try (TestServer s = new TestServer()) {
            HttpResponse<String> response = post(s, "/webhook", "{\"sender\":\"628123\"}",
                    "Content-Type", "application/json", "X-WaMC-Token", s.token);
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("\"ok\":false"));
        }
    }

    @Test
    void webhookAcceptsFormEncodedBody() throws Exception {
        try (TestServer s = new TestServer()) {
            HttpResponse<String> response = post(s, "/webhook", "message=halo+form&sender=628",
                    "Content-Type", "application/x-www-form-urlencoded", "X-WaMC-Token", s.token);
            assertEquals(200, response.statusCode());
            assertEquals("halo form", s.api.receivedMessages.get(0));
        }
    }

    @Test
    void docsRespectAcceptHeaderAndEnabledFlag() throws Exception {
        try (TestServer s = new TestServer()) {
            HttpResponse<String> html = get(s, "/", "Accept", "text/html");
            assertEquals(200, html.statusCode());
            assertTrue(html.headers().firstValue("content-type").orElse("").startsWith("text/html"));
            assertTrue(html.body().contains("WaMC docs"));

            HttpResponse<String> json = get(s, "/", "Accept", "application/json");
            assertTrue(json.headers().firstValue("content-type").orElse("").startsWith("application/json"));

            assertEquals(200, get(s, "/docs").statusCode());

            s.api.docsEnabled = false;
            assertEquals(404, get(s, "/docs").statusCode());
            assertEquals(404, get(s, "/docs", "Accept", "text/html").statusCode());
            assertTrue(get(s, "/", "Accept", "text/html").headers().firstValue("content-type")
                    .orElse("").startsWith("application/json"));
        }
    }

    @Test
    void logoAndResourcePackAreServed() throws Exception {
        try (TestServer s = new TestServer()) {
            HttpResponse<String> logo = get(s, "/logo.png");
            assertEquals(200, logo.statusCode());
            assertEquals("image/png", logo.headers().firstValue("content-type").orElse(""));

            s.router.setResourcePack(new byte[] { 1, 2, 3, 4 });
            HttpResponse<String> pack = get(s, "/pack.zip");
            assertEquals(200, pack.statusCode());
            assertEquals("application/zip", pack.headers().firstValue("content-type").orElse(""));
        }
    }

    // ------------------------------------------------------------------ raw socket protocol tests

    private String rawExchange(int port, String request) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(4000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            return readResponse(socket.getInputStream());
        }
    }

    private String readResponse(InputStream in) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        int read;
        try {
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
                String text = buffer.toString(StandardCharsets.ISO_8859_1);
                int headerEnd = text.indexOf("\r\n\r\n");
                if (headerEnd >= 0) {
                    int length = contentLength(text.substring(0, headerEnd));
                    int bodyLength = buffer.size() - (headerEnd + 4);
                    if (bodyLength >= length) break;
                }
            }
        } catch (java.net.SocketTimeoutException ignored) {
            // keep-alive response without Connection: close
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private int contentLength(String head) {
        for (String line : head.split("\r\n")) {
            if (line.toLowerCase().startsWith("content-length:")) {
                try {
                    return Integer.parseInt(line.substring(15).trim());
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }

    @Test
    void oversizedBodyGets413() throws Exception {
        try (TestServer s = new TestServer()) {
            String response = rawExchange(s.port,
                    "POST /webhook HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
                            + "Content-Length: 2000000\r\n\r\n");
            assertTrue(response.startsWith("HTTP/1.1 413"), response);
        }
    }

    @Test
    void malformedRequestsGet400AndServerKeepsWorking() throws Exception {
        try (TestServer s = new TestServer()) {
            assertTrue(rawExchange(s.port, "GARBAGE\r\n\r\n").startsWith("HTTP/1.1 400"));
            assertTrue(rawExchange(s.port, "GET /health HTTP/9.9\r\n\r\n").startsWith("HTTP/1.1 505"));
            assertTrue(rawExchange(s.port,
                    "GET /" + "a".repeat(3000) + " HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 414"));
            assertTrue(rawExchange(s.port,
                    "GET /health HTTP/1.1\r\nBad Header Name: x\r\n\r\n").startsWith("HTTP/1.1 400"));

            // The server is still healthy after all those bad requests.
            assertEquals(200, get(s, "/health").statusCode());
        }
    }

    @Test
    void keepAliveServesTwoRequestsOnOneSocket() throws Exception {
        try (TestServer s = new TestServer(); Socket socket = new Socket("127.0.0.1", s.port)) {
            socket.setSoTimeout(4000);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();

            out.write("GET /health HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            String first = readResponse(in);
            assertTrue(first.startsWith("HTTP/1.1 200"), first);
            assertFalse(first.contains("Connection: close"));

            out.write("GET /health HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            String second = readResponse(in);
            assertTrue(second.startsWith("HTTP/1.1 200"), second);
        }
    }

    @Test
    void chunkedBodyIsAccepted() throws Exception {
        try (TestServer s = new TestServer()) {
            String body = "{\"message\":\"chunked hello\"}";
            String request = "POST /webhook HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
                    + "X-WaMC-Token: " + s.token + "\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                    + Integer.toHexString(body.length()) + "\r\n" + body + "\r\n0\r\n\r\n";
            String response = rawExchange(s.port, request);
            assertTrue(response.startsWith("HTTP/1.1 200"), response);
            assertEquals("chunked hello", s.api.receivedMessages.get(0));
        }
    }

    @Test
    void expectContinueIsHandled() throws Exception {
        try (TestServer s = new TestServer(); Socket socket = new Socket("127.0.0.1", s.port)) {
            socket.setSoTimeout(4000);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            String body = "{\"message\":\"continue hello\"}";
            String head = "POST /webhook HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
                    + "X-WaMC-Token: " + s.token + "\r\nExpect: 100-continue\r\n"
                    + "Content-Length: " + body.length() + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            byte[] interim = new byte[25];
            int read = in.read(interim);
            assertTrue(new String(interim, 0, Math.max(read, 0), StandardCharsets.ISO_8859_1)
                    .startsWith("HTTP/1.1 100 Continue"), "harus ada 100 Continue");

            out.write(body.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            String response = readResponse(in);
            assertTrue(response.startsWith("HTTP/1.1 200"), response);
            assertEquals("continue hello", s.api.receivedMessages.get(0));
        }
    }

    @Test
    void rateLimitReturns429AfterThreshold() throws Exception {
        try (TestServer s = new TestServer()) {
            s.router.setRateLimit(3, 60_000L);
            assertEquals(200, get(s, "/health").statusCode());
            assertEquals(200, get(s, "/health").statusCode());
            assertEquals(200, get(s, "/health").statusCode());
            assertEquals(429, get(s, "/health").statusCode());
        }
    }
}