package cv.yuhtine.wamc.core;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-key fixed-window rate limiter.
 *
 * <p>Entries belong to one time window and are purged lazily at the first request of every
 * new window, so the tracking map is bounded by the number of distinct keys seen in the
 * current window — it can never grow without bound.
 */
public final class RateLimiter {

    private final int maxRequests;
    private final long windowMs;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private volatile long lastPurgeWindow = Long.MIN_VALUE;

    public RateLimiter(int maxRequests, long windowMs) {
        this(maxRequests, windowMs, System::currentTimeMillis);
    }

    public RateLimiter(int maxRequests, long windowMs, LongSupplier clock) {
        this.maxRequests = Math.max(1, maxRequests);
        this.windowMs = Math.max(1L, windowMs);
        this.clock = clock;
    }

    /** @return {@code true} when the request is allowed, {@code false} when the limit is hit */
    public boolean allow(String key) {
        long currentWindow = clock.getAsLong() / windowMs;
        purgeIfNeeded(currentWindow);

        int[] count = { 0 };
        windows.compute(key, (ignored, existing) -> {
            Window window = existing == null || existing.windowId != currentWindow
                    ? new Window(currentWindow)
                    : existing;
            window.count++;
            count[0] = window.count;
            return window;
        });
        return count[0] <= maxRequests;
    }

    /** Number of keys currently tracked (visible for tests / diagnostics). */
    public int trackedKeys() {
        return windows.size();
    }

    /** Remove entries whose window has ended. Runs at most once per window. */
    public int purgeExpired() {
        return purge(clock.getAsLong() / windowMs);
    }

    private void purgeIfNeeded(long currentWindow) {
        if (lastPurgeWindow == currentWindow) return;
        purge(currentWindow);
    }

    private int purge(long currentWindow) {
        synchronized (this) {
            if (lastPurgeWindow == currentWindow) return 0;
            int before = windows.size();
            windows.entrySet().removeIf(entry -> entry.getValue().windowId < currentWindow);
            lastPurgeWindow = currentWindow;
            return before - windows.size();
        }
    }

    public int maxRequests() {
        return maxRequests;
    }

    public long windowMs() {
        return windowMs;
    }

    private static final class Window {
        final long windowId;
        int count;

        Window(long windowId) {
            this.windowId = windowId;
        }
    }
}