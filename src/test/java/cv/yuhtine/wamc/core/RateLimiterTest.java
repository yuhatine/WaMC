package cv.yuhtine.wamc.core;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimiterTest {

    @Test
    void allowsUpToLimitThenBlocks() {
        AtomicLong now = new AtomicLong(1_000);
        RateLimiter limiter = new RateLimiter(3, 1_000, now::get);

        assertTrue(limiter.allow("1.2.3.4"));
        assertTrue(limiter.allow("1.2.3.4"));
        assertTrue(limiter.allow("1.2.3.4"));
        assertFalse(limiter.allow("1.2.3.4"));
        assertEquals(1, limiter.trackedKeys());
    }

    @Test
    void differentKeysAreIndependent() {
        AtomicLong now = new AtomicLong(1_000);
        RateLimiter limiter = new RateLimiter(1, 1_000, now::get);

        assertTrue(limiter.allow("a"));
        assertFalse(limiter.allow("a"));
        assertTrue(limiter.allow("b"));
        assertEquals(2, limiter.trackedKeys());
    }

    @Test
    void counterResetsWhenWindowRollsOver() {
        AtomicLong now = new AtomicLong(1_000);
        RateLimiter limiter = new RateLimiter(1, 1_000, now::get);

        assertTrue(limiter.allow("a"));
        assertFalse(limiter.allow("a"));
        now.addAndGet(1_000);
        assertTrue(limiter.allow("a"));
    }

    @Test
    void entriesFromOldWindowsArePurgedSoMapCannotGrowForever() {
        AtomicLong now = new AtomicLong(0);
        RateLimiter limiter = new RateLimiter(100, 1_000, now::get);

        for (int i = 0; i < 500; i++) {
            assertTrue(limiter.allow("ip-" + i));
        }
        assertEquals(500, limiter.trackedKeys());

        // Next window: the first request triggers the purge of all expired entries.
        now.addAndGet(1_000);
        assertTrue(limiter.allow("fresh"));
        assertEquals(1, limiter.trackedKeys());

        // And again in the following window.
        now.addAndGet(1_000);
        assertTrue(limiter.allow("fresh-2"));
        assertEquals(1, limiter.trackedKeys());
    }

    @Test
    void explicitPurgeRemovesExpiredEntries() {
        AtomicLong now = new AtomicLong(0);
        RateLimiter limiter = new RateLimiter(100, 1_000, now::get);

        limiter.allow("old");
        assertEquals(1, limiter.trackedKeys());

        now.addAndGet(1_000); // window berikutnya, belum ada request baru
        assertEquals(1, limiter.purgeExpired());
        assertEquals(0, limiter.trackedKeys());

        // Idempoten dalam window yang sama
        assertEquals(0, limiter.purgeExpired());
    }
}