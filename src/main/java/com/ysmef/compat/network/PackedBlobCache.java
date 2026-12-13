package com.ysmef.compat.network;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded, reference-aware LRU cache of packed model packages (performance finding F8a).
 *
 * <p>Every client that lacks a model asks for that model separately, so on a join wave the server's
 * single IO thread used to locate, read, serialize and SHA-256 the same package once per client - up to
 * {@code maxConcurrentTransfers} complete copies of the same bytes in memory, re-read for the next
 * client as soon as the previous transfer ended. This cache holds the packed bytes per model id so all
 * downloads of one model share one array, and a repeated request skips both the read and the hash. It is
 * only consulted after the caller has verified the model's metadata signature, so an edited package can
 * never be served from a stale entry.
 *
 * <p><b>Memory bound.</b> At most {@code maxEntries} entries, each one packed package (content at most
 * the configured transfer limit plus the blob header). Entries a live download still reads are never
 * evicted ({@code refs > 0}), which both keeps an in-flight transfer's array alive by construction and
 * bounds the cache by the number of downloads the server allows: with the default 3 concurrent
 * transfers and 64 MiB packages the cache holds at most 192 MiB, and a burst for the same model retains
 * one copy instead of one per player. Idle entries expire after {@link #trimIdle}'s TTL, so a one-off
 * join wave does not pin that worst case for the server's lifetime, and {@link #clear()} on server stop
 * drops everything.
 *
 * <p><b>Threading.</b> The transfer's single IO thread fills and reads the cache; the server thread
 * releases entries when a download ends, trims it once per tick (so a reloaded config can shrink the
 * bound without waiting for the next insert) and clears it on stop. Every method synchronizes on the
 * instance; a release that races a clear just decrements a detached entry.
 */
final class PackedBlobCache {

    /** One packed package; immutable except for the reference count, which is guarded by the cache lock. */
    static final class Entry {
        final long signature;
        final String sha256;
        final byte[] blob;
        int refs;
        /** Liveness-clock stamp of the last add/acquire, for {@link #trimIdle}; guarded by the lock. */
        long lastUsedAtNanos;

        Entry(long signature, String sha256, byte[] blob) {
            this.signature = signature;
            this.sha256 = sha256;
            this.blob = blob;
        }
    }

    /** Access-ordered, so eviction starts at the least recently used entry. */
    private final Map<String, Entry> entries = new LinkedHashMap<>(8, 0.75f, true);

    /**
     * A valid cache hit (same metadata signature and the requested hash), now referenced once for the
     * caller; or {@code null}. On a signature mismatch the stale entry is dropped: the package on disk
     * changed, so the caller has to pack again (and will report the change to the client if the hash
     * differs from the offer).
     */
    synchronized Entry acquire(String modelId, long signature, String sha256) {
        Entry entry = entries.get(modelId);
        if (entry == null) {
            return null;
        }
        if (entry.signature != signature) {
            entries.remove(modelId);
            return null;
        }
        if (!entry.sha256.equals(sha256)) {
            // The file is unchanged, but this client asked for a different (stale) hash: re-pack and let
            // the caller answer "changed" instead of serving bytes the client did not ask for.
            return null;
        }
        entry.refs++;
        entry.lastUsedAtNanos = System.nanoTime();
        return entry;
    }

    /** Store a freshly packed blob as referenced once by the caller; evicts to {@code maxEntries}. */
    synchronized Entry add(String modelId, long signature, String sha256, byte[] blob, int maxEntries) {
        Entry entry = new Entry(signature, sha256, blob);
        entry.refs = 1;
        entry.lastUsedAtNanos = System.nanoTime();
        entries.put(modelId, entry);
        evictTo(maxEntries);
        return entry;
    }

    /** Drop the caller's reference; the entry may stay cached (unreferenced) for the next download. */
    synchronized void release(Entry entry) {
        if (entry != null && entry.refs > 0) {
            entry.refs--;
        }
    }

    /** Forget a model entirely (its package disappeared, is auth-restricted again, or failed to pack). */
    synchronized void invalidate(String modelId) {
        entries.remove(modelId);
    }

    /** Apply the current config bound; cheap when already inside it. */
    synchronized void trim(int maxEntries) {
        evictTo(maxEntries);
    }

    /**
     * Drop unreferenced entries nobody has asked for within {@code ttlNanos}.
     *
     * <p>The entry bound alone only bounds the cache <i>while it is being used</i>: one join wave can
     * fill it and then no download touches it again, keeping up to the entry bound worth of package
     * bytes for the server's whole uptime. A cached blob is only valuable to a near-simultaneous
     * request (another client lacking the same model), so idle entries expire instead of being pinned
     * by the count bound. Referenced entries never expire: an in-flight transfer still reads them.
     */
    synchronized void trimIdle(long nowNanos, long ttlNanos) {
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry entry = iterator.next().getValue();
            if (entry.refs == 0 && nowNanos - entry.lastUsedAtNanos > ttlNanos) {
                iterator.remove();
            }
        }
    }

    /** Server stop: release every array the cache still holds. */
    synchronized void clear() {
        entries.clear();
    }

    /** Number of cached packages; for tests and diagnostics. */
    synchronized int size() {
        return entries.size();
    }

    /**
     * Evict least-recently-used entries that nobody is reading until at most {@code maxEntries} remain.
     * Referenced entries are skipped; the number of those is bounded by the server's concurrent-transfer
     * limit, so the cache cannot grow without bound - the next release followed by a trim drops them.
     */
    private void evictTo(int maxEntries) {
        int max = Math.max(1, maxEntries);
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (entries.size() > max && iterator.hasNext()) {
            Entry candidate = iterator.next().getValue();
            if (candidate.refs == 0) {
                iterator.remove();
            }
        }
    }
}
