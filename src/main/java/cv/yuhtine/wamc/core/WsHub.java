package cv.yuhtine.wamc.core;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.logging.Logger;

/** Registry of live WebSocket clients and the fan-out for bridge events. */
public final class WsHub {

    private static final Logger LOG = Logger.getLogger("WaMC");

    private final List<WsClient> clients = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private final int maxClients;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile BiConsumer<WsClient, String> messageHandler = (client, text) -> {};

    public WsHub(HttpServer server, int maxClients) {
        this.server = server;
        this.maxClients = Math.max(1, maxClients);
    }

    public void onMessage(BiConsumer<WsClient, String> handler) {
        this.messageHandler = handler == null ? (client, text) -> {} : handler;
    }

    /** @return {@code false} when the hub is full or stopping */
    public boolean add(WsClient client) {
        if (closed.get()) {
            client.close(1013, "server stopping");
            return false;
        }
        if (clients.size() >= maxClients) {
            client.close(1008, "max clients reached");
            return false;
        }
        clients.add(client);
        client.onClose(this::remove);
        client.startReader(text -> {
            try {
                messageHandler.accept(client, text);
            } catch (Throwable t) {
                LOG.warning("Pesan WS gagal diproses: " + t);
            }
        });
        LOG.info("Client WS terhubung dari " + client.remote() + " (total " + clients.size() + ")");
        return true;
    }

    public void remove(WsClient client) {
        if (clients.remove(client)) {
            LOG.info("Client WS terputus: " + client.remote() + " (sisa " + clients.size() + ")");
        }
    }

    /** Fan an event out to every connected client. Non-blocking. */
    public void broadcast(String json) {
        if (clients.isEmpty() || json == null) return;
        for (WsClient client : clients) {
            if (client.isOpen()) client.send(json);
        }
    }

    public int size() {
        return clients.size();
    }

    public void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        for (WsClient client : clients) {
            client.close(1001, "server stopping");
        }
        clients.clear();
    }
}