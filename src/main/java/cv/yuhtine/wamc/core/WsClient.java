package cv.yuhtine.wamc.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Server side of RFC 6455. One virtual thread reads frames, another drains a bounded
 * outbound queue, so a slow client can never block the server or other clients.
 */
public final class WsClient {

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_FRAME_BYTES = 1 << 20;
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

    private WsClient(Socket socket, InputStream in, OutputStream out, String remote, Runnable closeHook) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.remote = remote;
        this.closeHook = closeHook;
    }

    /** Complete the HTTP upgrade and start the reader/writer threads. */
    public static WsClient upgrade(HttpCall call, Runnable closeHook) throws IOException {
        String key = call.webSocketKey();
        if (key == null || key.isBlank()) throw new IOException("missing Sec-WebSocket-Key");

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

        WsClient client = new WsClient(call.socket, call.input(), call.output(),
                call.remoteAddress(), closeHook);
        return client;
    }

    public void onClose(Consumer<WsClient> handler) {
        this.closeHandler = handler == null ? client -> {} : handler;
    }

    /** Start the reader/writer threads once the application knows its message handler. */
    public void startReader(Consumer<String> onMessage) {
        this.messageHandler = onMessage == null ? text -> {} : onMessage;
        if (open.get()) {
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
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long length = b1 & 0x7F;

                if (length == 126) {
                    length = ((in.read() & 0xFFL) << 8) | (in.read() & 0xFFL);
                } else if (length == 127) {
                    length = 0;
                    for (int i = 0; i < 8; i++) {
                        length = (length << 8) | (in.read() & 0xFFL);
                    }
                }
                if (length < 0 || length > MAX_FRAME_BYTES) {
                    close(1009, "frame too large");
                    break;
                }

                byte[] mask = null;
                if (masked) {
                    mask = readExactly(4);
                }
                byte[] payload = readExactly((int) length);
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i & 3];
                    }
                }

                switch (opcode) {
                    case 0x0, 0x1, 0x2 -> {
                        if (opcode != 0x0) fragmentOpcode = opcode;
                        if (fragmented.size() + payload.length > MAX_FRAME_BYTES) {
                            close(1009, "message too large");
                            return;
                        }
                        fragmented.writeBytes(payload);
                        if (fin) {
                            String text = fragmented.toString(StandardCharsets.UTF_8);
                            fragmented.reset();
                            fragmentOpcode = -1;
                            if (!text.isEmpty()) {
                                try {
                                    messageHandler.accept(text);
                                } catch (Throwable t) {
                                    LOG.warning("Handler pesan WS gagal: " + t);
                                }
                            }
                        }
                    }
                    case 0x8 -> {
                        close(1000, "bye");
                        return;
                    }
                    case 0x9 -> sendFrame(0xA, payload);
                    case 0xA -> { /* pong: ignore */ }
                    default -> { /* ignore reserved opcodes */ }
                }
            }
        } catch (Throwable t) {
            // connection reset / closed
        } finally {
            close(1001, "closing");
        }
    }

    private void writeLoop() {
        try {
            while (open.get()) {
                String text = queue.poll(1, TimeUnit.SECONDS);
                if (text == null) continue;
                sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            // connection dropped
        } finally {
            close(1001, "closing");
        }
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
            byte[] body = reason.getBytes(StandardCharsets.UTF_8);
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