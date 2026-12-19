package cv.yuhtine.wamc.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Minimal RFC 6455 client used by the protocol tests (raw sockets, no dependencies). */
final class RawWsClient implements AutoCloseable {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final boolean upgraded;
    private final String statusLine;
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private volatile int closeCode = -1;
    private volatile String closeReason = "";
    private volatile int pongs;

    private RawWsClient(Socket socket, InputStream in, OutputStream out, boolean upgraded, String statusLine) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.upgraded = upgraded;
        this.statusLine = statusLine;
    }

    static RawWsClient connect(int port, String path, Map<String, String> extraHeaders, int timeoutMs)
            throws IOException {
        return connect(port, path, extraHeaders, timeoutMs, "13");
    }

    static RawWsClient connect(int port, String path, Map<String, String> extraHeaders, int timeoutMs,
                               String wsVersion) throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(timeoutMs);
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();

        byte[] keyBytes = new byte[16];
        new java.security.SecureRandom().nextBytes(keyBytes);
        String key = java.util.Base64.getEncoder().encodeToString(keyBytes);

        StringBuilder head = new StringBuilder(256);
        head.append("GET ").append(path).append(" HTTP/1.1\r\n");
        head.append("Host: 127.0.0.1\r\n");
        head.append("Upgrade: websocket\r\n");
        head.append("Connection: Upgrade\r\n");
        head.append("Sec-WebSocket-Version: ").append(wsVersion).append("\r\n");
        head.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
            head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
        }
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        String statusLine = readLine(in);
        // Drain the rest of the response headers.
        String line;
        do {
            line = readLine(in);
        } while (line != null && !line.isEmpty());

        return new RawWsClient(socket, in, out, statusLine != null && statusLine.contains(" 101 "), statusLine);
    }

    boolean isUpgraded() {
        return upgraded;
    }

    String statusLine() {
        return statusLine == null ? "" : statusLine;
    }

    int pongs() {
        return pongs;
    }

    void sendText(String text) throws IOException {
        sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8), true);
    }

    void sendPing() throws IOException {
        sendFrame(0x9, new byte[0], true);
    }

    void sendClose(int code, String reason) throws IOException {
        byte[] body = reason.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[2 + body.length];
        payload[0] = (byte) (code >> 8);
        payload[1] = (byte) code;
        System.arraycopy(body, 0, payload, 2, body.length);
        sendFrame(0x8, payload, true);
    }

    /** Sends a frame; {@code masked=false} lets tests violate RFC 6455 on purpose. */
    void sendFrame(int opcode, byte[] payload, boolean masked) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 8);
        frame.write(0x80 | opcode);
        int length = payload.length;
        if (length < 126) {
            frame.write((masked ? 0x80 : 0x00) | length);
        } else {
            frame.write((masked ? 0x80 : 0x00) | 126);
            frame.write((length >>> 8) & 0xFF);
            frame.write(length & 0xFF);
        }
        if (masked) {
            byte[] mask = new byte[] { 1, 2, 3, 4 };
            frame.write(mask);
            for (int i = 0; i < payload.length; i++) frame.write(payload[i] ^ mask[i % 4]);
        } else {
            frame.write(payload);
        }
        out.write(frame.toByteArray());
        out.flush();
    }

    /** Reads one frame, blocking up to {@code timeoutMs}. Returns false on timeout/EOF. */
    boolean readFrame(Consumer<String> textConsumer, long timeoutMs) throws IOException {
        socket.setSoTimeout((int) Math.max(1, Math.min(timeoutMs, Integer.MAX_VALUE)));
        int b0;
        try {
            b0 = in.read();
        } catch (java.net.SocketTimeoutException e) {
            return false;
        }
        if (b0 < 0) return false;
        int b1 = in.read();
        if (b1 < 0) return false;

        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long length = b1 & 0x7F;
        if (length == 126) {
            int hi = in.read();
            int lo = in.read();
            length = ((hi & 0xFFL) << 8) | (lo & 0xFFL);
        } else if (length == 127) {
            length = 0;
            for (int i = 0; i < 8; i++) length = (length << 8) | (in.read() & 0xFFL);
        }
        byte[] mask = masked ? readFully(4) : new byte[4];
        byte[] payload = readFully((int) length);
        if (masked) {
            for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
        }

        switch (opcode) {
            case 0x1 -> {
                String text = new String(payload, StandardCharsets.UTF_8);
                messages.add(text);
                if (textConsumer != null) textConsumer.accept(text);
            }
            case 0x8 -> {
                closeCode = payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : 1005;
                closeReason = payload.length > 2
                        ? new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8) : "";
            }
            case 0x9 -> sendFrame(0xA, payload, true); // reply pong
            case 0xA -> pongs++;
            default -> { /* binary / other: ignore */ }
        }
        return true;
    }

    /** Blocks until a close frame arrives (or timeout) and returns the close code. */
    int awaitClose(long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (closeCode < 0 && System.currentTimeMillis() < deadline) {
            if (!readFrame(null, Math.max(1, deadline - System.currentTimeMillis()))) break;
        }
        return closeCode;
    }

    /** Reads frames until a text frame containing {@code needle} arrives. */
    String awaitTextContaining(String needle, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            for (String message : messages) {
                if (message.contains(needle)) return message;
            }
            if (!readFrame(null, Math.max(1, deadline - System.currentTimeMillis()))) break;
        }
        for (String message : messages) {
            if (message.contains(needle)) return message;
        }
        return null;
    }

    int closeCode() {
        return closeCode;
    }

    List<String> messages() {
        return messages;
    }

    private byte[] readFully(int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new IOException("eof");
            offset += read;
        }
        return data;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(64);
        int previous = -1;
        while (true) {
            int b = in.read();
            if (b < 0) return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
            if (previous == '\r' && b == '\n') {
                String value = line.toString(StandardCharsets.ISO_8859_1);
                return value.substring(0, value.length() - 1);
            }
            line.write(b);
            previous = b;
            if (line.size() > 1024) return line.toString(StandardCharsets.ISO_8859_1);
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // already closed
        }
    }
}