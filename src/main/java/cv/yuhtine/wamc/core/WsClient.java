package cv.yuhtine.wamc.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Server side of RFC 6455.
 *
 * <p>One virtual thread reads frames, another drains a bounded outbound queue, so a slow
 * client can never block the server or other clients. Protocol violations are rejected with
 * the proper close code (1002 protocol error, 1007 invalid UTF-8, 1009 too big) instead of
 * being ignored.
 */
public final class WsClient {

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_FRAME_BYTES = 1 << 20;
    private static final long PING_INTERVAL_MS = 30_000L;
    private static final long PONG_TIMEOUT_MS = 90_000L;
    private static final Logger LOG = Logger.getLogger("WaMC");

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final String remote;
    private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(256);
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final AtomicLong dropped = new AtomicLong();
    private final Runnable closeHook;
    private volatile Consumer<String> messageHandler = text -> {};
    private volatile Consumer<WsClient> closeHandler = client -> {};
    private volatile long lastPongAt = System.currentTimeMillis();

    private WsClient(Socket socket, InputStream in, OutputStream out, String remote, Runnable closeHook) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.remote = remote;
        this.closeHook = closeHook;
    }

    /** Handshake failure that maps directly to an HTTP response. */
    public static final class WsHandshakeException extends IOException {
        public final int status;
        public final Map<String, String> headers;

        public WsHandshakeException(int status, String message, Map<String, String> headers) {
            super(message);
            this.status = status;
            this.headers = headers == null ? Map.of() : headers;
        }
    }

    /** Validate the upgrade request, complete the 101 response and return the client. */
    public static WsClient upgrade(HttpCall call, Runnable closeHook) throws IOException {
        String version = call.header("sec-websocket-version").trim();
        if (!"13".equals(version)) {
            throw new WsHandshakeException(426, "Sec-WebSocket-Version 13 required",
                    Map.of("Sec-WebSocket-Version", "13"));
        }
        String key = call.webSocketKey();
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new WsHandshakeException(400, "missing Sec-WebSocket-Key", Map.of());
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(key.trim());
        } catch (IllegalArgumentException e) {
            throw new WsHandshakeException(400, "invalid Sec-WebSocket-Key", Map.of());
        }
        if (decoded.length != 16) {
            throw new WsHandshakeException(400, "Sec-WebSocket-Key must be 16 bytes", Map.of());
        }

        String accept;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1")
                    .digest((key.trim() + GUID).getBytes(StandardCharsets.US_ASCII));
            accept = Base64.getEncoder().encodeToString(digest);
        } catch (Exception e) {
            throw new IOException("SHA-1 tidak tersedia", e);
        }

        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        call.output().write(response.getBytes(StandardCharsets.ISO_8859_1));
        call.output().flush();
        call.markUpgraded();

        try {
            call.socket.setSoTimeout(0);
            call.socket.setTcpNoDelay(true);
        } catch (Exception ignored) {
            // keep default socket options
        }

        return new WsClient(call.socket, call.input(), call.output(),
                call.remoteAddress(), closeHook);
    }

    public void onClose(Consumer<WsClient> handler) {
        this.closeHandler = handler == null ? client -> {} : handler;
    }

    /** Start the reader/writer threads once the application knows its message handler. */
    public void startReader(Consumer<String> onMessage) {
        this.messageHandler = onMessage == null ? text -> {} : onMessage;
        if (open.get()) {
            lastPongAt = System.currentTimeMillis();
            Thread.ofVirtual().name("WaMC-WS-Reader").start(this::readLoop);
            Thread.ofVirtual().name("WaMC-WS-Writer").start(this::writeLoop);
        }
    }

    private void readLoop() {
        ByteArrayOutputStream fragmented = new ByteArrayOutputStream(256);
        int fragmentOpcode = -1;
        try {
            while (open.get()) {
                int b0 = in.read();
                if (b0 < 0) break;
                int b1 = in.read();
                if (b1 < 0) break;

                boolean fin = (b0 & 0x80) != 0;
                if ((b0 & 0x70) != 0) {            // RSV1-3: no extensions are negotiated
                    close(1002, "reserved bits set");
                    return;
                }
                int opcode = b0 & 0x0F;
                if (opcode != 0x0 && opcode != 0x1 && opcode != 0x2
                        && opcode != 0x8 && opcode != 0x9 && opcode != 0xA) {
                    close(1002, "unknown opcode");
                    return;
                }
                boolean control = opcode >= 0x8;
                boolean masked = (b1 & 0x80) != 0;
                if (!masked) {                      // RFC 6455: clients MUST mask
                    close(1002, "client frames must be masked");
                    return;
                }

                long length = b1 & 0x7F;
                if (length == 126) {
                    int hi = in.read();
                    int lo = in.read();
                    if (hi < 0 || lo < 0) break;
                    length = ((hi & 0xFFL) << 8) | (lo & 0xFFL);
                } else if (length == 127) {
                    length = 0;
                    for (int i = 0; i < 8; i++) {
                        int b = in.read();
                        if (b < 0) throw new IOException("eof");
                        length = (length << 8) | (b & 0xFFL);
                    }
                }
                if (control && (!fin || length > 125)) {
                    close(1002, "invalid control frame");
                    return;
                }
                if (length < 0 || length > MAX_FRAME_BYTES) {
                    close(1009, "frame too large");
                    return;
                }

                byte[] mask = readExactly(4);
                byte[] payload = readExactly((int) length);
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i & 3];
                }

                if (control) {
                    switch (opcode) {
                        case 0x8 -> {
                            int code = 1000;
                            String reason = "";
                            if (payload.length == 1) {
                                close(1002, "invalid close frame");
                                return;
                            }
                            if (payload.length >= 2) {
                                code = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                                reason = new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
                            }
                            close(code, reason);
                            return;
                        }
                        case 0x9 -> sendFrame(0xA, payload);
                        case 0xA -> lastPongAt = System.currentTimeMillis();
                        default -> { /* unreachable */ }
                    }
                    continue;
                }

                // Data frames (text / binary / continuation)
                if (opcode == 0x0) {
                    if (fragmentOpcode < 0) {
                        close(1002, "unexpected continuation frame");
                        return;
                    }
                } else {
                    if (fragmentOpcode >= 0) {
                        close(1002, "interleaved data frame");
                        return;
                    }
                    fragmentOpcode = opcode;
                }
                if (fragmented.size() + payload.length > MAX_FRAME_BYTES) {
                    close(1009, "message too large");
                    return;
                }
                fragmented.writeBytes(payload);

                if (fin) {
                    byte[] message = fragmented.toByteArray();
                    int messageOpcode = fragmentOpcode;
                    fragmented.reset();
                    fragmentOpcode = -1;

                    if (messageOpcode == 0x1) {
                        String text;
                        try {
                            text = decodeUtf8(message);
                        } catch (CharacterCodingException e) {
                            close(1007, "invalid UTF-8");
                            return;
                        }
                        if (!text.isEmpty()) {
                            try {
                                messageHandler.accept(text);
                            } catch (Throwable t) {
                                LOG.warning("Handler pesan WS gagal: " + t);
                            }
                        }
                    }
                    // binary frames (0x2) are accepted and ignored
                }
            }
        } catch (Throwable t) {
            // connection reset / closed
        } finally {
            close(1001, "closing");
        }
    }

    private void writeLoop() {
        long lastPingAt = System.currentTimeMillis();
        try {
            while (open.get()) {
                String text = queue.poll(1, TimeUnit.SECONDS);
                if (text != null) {
                    sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
                }
                long now = System.currentTimeMillis();
                if (now - lastPongAt > PONG_TIMEOUT_MS) {
                    LOG.fine("WS " + remote + " tidak menjawab ping — ditutup");
                    close(1001, "ping timeout");
                    return;
                }
                if (now - lastPingAt >= PING_INTERVAL_MS) {
                    lastPingAt = now;
                    sendFrame(0x9, new byte[0]);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            // connection dropped
        } finally {
            close(1001, "closing");
        }
    }

    private static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private byte[] readExactly(int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new IOException("eof");
            offset += read;
        }
        return data;
    }

    private void sendFrame(int opcode, byte[] payload) throws IOException {
        synchronized (out) {
            ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 10);
            frame.write(0x80 | opcode);
            int length = payload.length;
            if (length < 126) {
                frame.write(length);
            } else if (length < 65536) {
                frame.write(126);
                frame.write((length >>> 8) & 0xFF);
                frame.write(length & 0xFF);
            } else {
                frame.write(127);
                for (int i = 7; i >= 0; i--) {
                    frame.write((int) (((long) length >>> (8 * i)) & 0xFF));
                }
            }
            frame.write(payload);
            out.write(frame.toByteArray());
            out.flush();
        }
    }

    /** Queue a text frame. Never blocks; drops the message when the client is too slow. */
    public void send(String text) {
        if (!open.get() || text == null) return;
        if (!queue.offer(text)) {
            long count = dropped.incrementAndGet();
            if (count == 1) {
                LOG.warning("Client WS " + remote + " lambat — event dibuang.");
            }
        }
    }

    public String remote() {
        return remote;
    }

    public boolean isOpen() {
        return open.get();
    }

    public void close(int code, String reason) {
        if (!open.compareAndSet(true, false)) return;
        try {
            byte[] body = reason == null ? new byte[0] : reason.getBytes(StandardCharsets.UTF_8);
            if (body.length > 123) {
                byte[] trimmed = new byte[123];
                System.arraycopy(body, 0, trimmed, 0, 123);
                body = trimmed;
            }
            byte[] payload = new byte[body.length + 2];
            payload[0] = (byte) ((code >> 8) & 0xFF);
            payload[1] = (byte) (code & 0xFF);
            System.arraycopy(body, 0, payload, 2, body.length);
            sendFrame(0x8, payload);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            socket.close();
        } catch (IOException ignored) {
            // already closed
        }
        try {
            closeHandler.accept(this);
        } catch (Throwable ignored) {
            // listener error
        }
        if (closeHook != null) {
            try {
                closeHook.run();
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }
}