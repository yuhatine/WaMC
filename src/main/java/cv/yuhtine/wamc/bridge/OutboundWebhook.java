package cv.yuhtine.wamc.bridge;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/**
 * Optional MC -&gt; WhatsApp delivery through an outgoing webhook. Events are queued on a
 * bounded buffer and POSTed by a single daemon thread, so a dead endpoint can never stall
 * the server or grow memory without bound.
 */
public final class OutboundWebhook {

    private static final Logger LOG = Logger.getLogger("WaMC");

    private final HttpClient http;
    private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(256);
    private final AtomicReference<String> url = new AtomicReference<>("");
    private final AtomicReference<String> token = new AtomicReference<>("");
    private final AtomicLong dropped = new AtomicLong();
    private volatile boolean running = true;

    public OutboundWebhook() {
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        Thread.ofVirtual().name("WaMC-OutboundWebhook").start(this::loop);
    }

    public void configure(String url, String token) {
        this.url.set(url == null ? "" : url.trim());
        this.token.set(token == null ? "" : token.trim());
    }

    public boolean enabled() {
        return !url.get().isEmpty();
    }

    public void offer(String json) {
        if (json == null || !enabled()) return;
        if (!queue.offer(json)) {
            long count = dropped.incrementAndGet();
            if (count == 1 || count % 100 == 0) {
                LOG.warning("Outbound webhook lambat — " + count + " event dibuang.");
            }
        }
    }

    private void loop() {
        while (running) {
            try {
                String payload = queue.poll(1, java.util.concurrent.TimeUnit.SECONDS);
                if (payload == null) continue;
                String target = url.get();
                if (target.isEmpty()) continue;
                post(target, payload);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                LOG.fine("Outbound webhook gagal: " + t);
            }
        }
    }

    private void post(String target, String payload) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(target))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "WaMC/1.0.1")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
            String secret = token.get();
            if (!secret.isEmpty()) builder.header("X-WaMC-Token", secret);

            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                LOG.fine("Outbound webhook HTTP " + status + ": " + response.body());
            }
        } catch (Throwable t) {
            LOG.fine("Outbound webhook error: " + t);
        }
    }

    public void shutdown() {
        running = false;
        queue.clear();
    }
}