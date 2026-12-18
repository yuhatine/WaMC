package cv.yuhtine.wamc.bridge;

import com.google.gson.JsonObject;
import cv.yuhtine.wamc.core.WsHub;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Single entry point for everything the bridge produces. An event is appended to the
 * in-memory log, fanned out to WebSocket clients and offered to the optional outbound
 * webhook — all non-blocking, safe to call from the main thread.
 */
public final class EventBus {

    private final WsHub hub;
    private final EventLog log;
    private final OutboundWebhook webhook;
    private final String serverName;
    private final AtomicLong ids = new AtomicLong();

    public EventBus(WsHub hub, EventLog log, OutboundWebhook webhook, String serverName) {
        this.hub = hub;
        this.log = log;
        this.webhook = webhook;
        this.serverName = serverName;
    }

    public JsonObject publish(String type, JsonObject data) {
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        event.addProperty("id", ids.incrementAndGet());
        event.addProperty("time", System.currentTimeMillis());
        event.addProperty("server", serverName);
        event.add("data", data == null ? new JsonObject() : data);

        String json = event.toString();
        log.add(event);
        hub.broadcast(json);
        webhook.offer(json);
        return event;
    }

    public String serverName() {
        return serverName;
    }
}