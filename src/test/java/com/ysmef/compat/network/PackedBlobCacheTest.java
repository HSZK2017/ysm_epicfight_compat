package com.ysmef.compat.network;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The shared packed-blob cache behind the model transfer (performance finding F8a): one array per
 * model for every download, invalidation on a metadata change, and a hard bound that is not weakened by
 * entries live transfers are still reading.
 */
class PackedBlobCacheTest {

    private static byte[] bytes(int value) {
        byte[] blob = new byte[64];
        Arrays.fill(blob, (byte) value);
        return blob;
    }

    @Test
    void aHitHandsOutTheSameArrayAndTakesAReference() {
        PackedBlobCache cache = new PackedBlobCache();
        byte[] blob = bytes(1);
        PackedBlobCache.Entry stored = cache.add("m", 10L, "sha", blob, 3);

        PackedBlobCache.Entry hit = cache.acquire("m", 10L, "sha");

        assertNotNull(hit);
        assertSame(stored, hit);
        assertSame(blob, hit.blob, "all downloads of a model must share one array");
        assertEquals(2, hit.refs);
        cache.release(hit);
        assertEquals(1, stored.refs);
    }

    @Test
    void aChangedSignatureInvalidatesInsteadOfServingStaleBytes() {
        PackedBlobCache cache = new PackedBlobCache();
        cache.add("m", 10L, "sha", bytes(1), 3);

        assertNull(cache.acquire("m", 11L, "sha"), "a package whose signature moved must not be served");
        assertEquals(0, cache.size(), "the stale entry is dropped, not kept for later");
        assertNull(cache.acquire("m", 10L, "sha"));
    }

    @Test
    void aDifferentRequestedHashIsNotServedFromTheEntry() {
        PackedBlobCache cache = new PackedBlobCache();
        cache.add("m", 10L, "new-hash", bytes(1), 3);

        // A client that was offered an older hash must be re-packed and told the package changed, never
        // handed bytes whose hash it did not ask for.
        assertNull(cache.acquire("m", 10L, "old-hash"));
        assertEquals(1, cache.size(), "an unchanged file's entry stays cached");
    }

    @Test
    void theLeastRecentlyUsedUnreferencedEntryIsEvictedToStayWithinTheBound() {
        PackedBlobCache cache = new PackedBlobCache();
        cache.release(cache.add("a", 1L, "a", bytes(1), 2));
        cache.release(cache.add("b", 1L, "b", bytes(2), 2));
        assertEquals(2, cache.size());

        cache.release(cache.add("c", 1L, "c", bytes(3), 2));

        assertEquals(2, cache.size(), "the cache never exceeds the configured entry bound");
        assertNull(cache.acquire("a", 1L, "a"), "'a' was the least recently used entry");
        assertNotNull(cache.acquire("b", 1L, "b"));
        assertNotNull(cache.acquire("c", 1L, "c"));
    }

    @Test
    void aReferencedEntryIsKeptEvenWhenItsModelIsLeastRecentlyUsed() {
        PackedBlobCache cache = new PackedBlobCache();
        PackedBlobCache.Entry inUse = cache.add("a", 1L, "a", bytes(1), 2);
        cache.release(cache.add("b", 1L, "b", bytes(2), 2));

        cache.release(cache.add("c", 1L, "c", bytes(3), 2));

        // 'a' is the LRU entry but a download still reads it; 'b' was evicted instead.
        assertSame(inUse, cache.acquire("a", 1L, "a"), "an in-flight download's array must stay reachable");
        assertNotNull(cache.acquire("c", 1L, "c"));
        assertNull(cache.acquire("b", 1L, "b"));
        assertEquals(2, cache.size());
    }

    @Test
    void droppingTheLastReferenceMakesTheEntryEvictable() {
        PackedBlobCache cache = new PackedBlobCache();
        PackedBlobCache.Entry entry = cache.add("a", 1L, "a", bytes(1), 1);
        cache.add("b", 1L, "b", bytes(2), 1);
        // Both are referenced by their caller, so the bound cannot be enforced yet: keeping a live
        // download's array is more important than the count, and the server caps live downloads itself.
        assertEquals(2, cache.size());

        cache.release(entry);
        cache.trim(1);

        assertEquals(1, cache.size(), "after release the bound is applied on the next trim");
    }

    @Test
    void idleUnreferencedEntriesExpireButLiveOnesDoNot() {
        PackedBlobCache cache = new PackedBlobCache();
        PackedBlobCache.Entry inUse = cache.add("live", 1L, "live", bytes(1), 4);
        cache.release(cache.add("idle", 1L, "idle", bytes(2), 4));

        cache.trimIdle(System.nanoTime() + 1_000_000L, 1_000_000_000L);
        assertEquals(2, cache.size(), "a short idle time must not evict a just-used entry");

        cache.trimIdle(System.nanoTime() + 5_000_000_000L, 1_000_000_000L);
        assertEquals(1, cache.size(), "the idle entry expires; the one a download still reads stays");
        assertSame(inUse, cache.acquire("live", 1L, "live"));
        assertNull(cache.acquire("idle", 1L, "idle"));
    }

    @Test
    void invalidateAndClearDropEverything() {
        PackedBlobCache cache = new PackedBlobCache();
        cache.add("a", 1L, "a", bytes(1), 4);
        cache.add("b", 1L, "b", bytes(2), 4);
        cache.invalidate("a");
        assertNull(cache.acquire("a", 1L, "a"));
        assertEquals(1, cache.size());

        cache.clear();
        assertEquals(0, cache.size());
        assertNull(cache.acquire("b", 1L, "b"));
    }
}
