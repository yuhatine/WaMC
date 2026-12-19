package cv.yuhtine.wamc.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Minimal HTTP/1.1 server on a single port, upgraded in place to WebSocket.
 * Uses one virtual thread per connection, so a few hundred idle Baileys clients
 * cost almost nothing — no thread pool to tune, no event loop to size.
 */
public final class HttpServer {

    /** Route/handler contract: return {@code true} to keep the connection alive. */
    public interface Handler {
        boolean handle(HttpCall call) throws IOException;
    }

    private final String bindAddress;
    private final int port;
    private final Handler handler;
    private final Logger logger;
    private final int maxConnections;

    private volatile boolean running;
    private volatile int localPort;
    private ServerSocket serverSocket;
    private Thread acceptor;
    private final AtomicInteger connections = new AtomicInteger();

    public HttpServer(String bindAddress, int port, int maxConnections, Handler handler, Logger logger) {
        this.bindAddress = bindAddress;
        this.port = port;
        this.maxConnections = maxConnections;
        this.handler = handler;
        this.logger = logger;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        String bind = bindAddress == null || bindAddress.isBlank() ? "0.0.0.0" : bindAddress;
        socket.bind(new InetSocketAddress(bind, port), 128);
        localPort = socket.getLocalPort();
        serverSocket = socket;
        running = true;
        acceptor = Thread.ofPlatform().name("WaMC-Acceptor").daemon(true).start(this::acceptLoop);
        logger.info("HTTP/WS server aktif di http://" + bind + ":" + port
                + "  (REST: /api/v1/*, Webhook: /webhook, WS: /ws)");
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                if (connections.get() >= maxConnections) {
                    closeQuietly(socket);
                    continue;
                }
                connections.incrementAndGet();
                Thread.ofVirtual().name("WaMC-Connection").start(() -> serve(socket));
            } catch (IOException e) {
                if (running) logger.warning("Gagal menerima koneksi: " + e.getMessage());
            }
        }
    }

    private void serve(Socket socket) {
        boolean handedOff = false;
        try {
            socket.setSoTimeout(20_000);
            socket.setTcpNoDelay(true);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            for (int request = 0; request < 200 && running; request++) {
                HttpCall call;
                try {
                    call = HttpCall.read(socket, in, out);
                } catch (HttpCall.HttpErrorException protocolError) {
                    // Bad request / oversized body / unsupported version: answer properly
                    // and close, rather than dropping the connection silently.
                    HttpCall.writeError(out, protocolError.status, protocolError.getMessage());
                    return;
                }
                if (call == null) return;
                boolean keepAlive = handler.handle(call);
                if (call.upgraded()) {
                    handedOff = true;   // WebSocket owns the socket now
                    return;
                }
                if (!keepAlive) return;
            }
        } catch (SocketTimeoutException | SocketException e) {
            // idle or reset connection: normal
        } catch (Throwable t) {
            logger.fine("Koneksi HTTP gagal: " + t);
        } finally {
            if (!handedOff) {
                closeQuietly(socket);
                connections.decrementAndGet();
            }
        }
    }

    public synchronized void stop() {
        if (!running) return;
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // nothing to do
            }
        }
        if (acceptor != null) {
            acceptor.interrupt();
            acceptor = null;
        }
        serverSocket = null;
    }

    public boolean isRunning() {
        return running;
    }

    /** Requested port (may be 0 for an ephemeral bind). */
    public int port() {
        return port;
    }

    /** Actual bound port — useful when the server was started on port 0. */
    public int localPort() {
        return localPort;
    }

    public int connections() {
        return connections.get();
    }

    /** Called by a WebSocket client when its upgraded connection finally closes. */
    public void releaseConnection() {
        connections.updateAndGet(current -> current > 0 ? current - 1 : 0);
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
            // already closed
        }
    }
}