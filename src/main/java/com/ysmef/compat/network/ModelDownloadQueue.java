package com.ysmef.compat.network;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Main-thread download admission: one active model, with bounded busy retries. */
final class ModelDownloadQueue<T> {
    enum Retry { IGNORED, QUEUED, EXHAUSTED }
    record Work<T>(String modelId, T offer) {}
    private static final int MAX_RETRIES = 3;
    private final Map<String, Entry<T>> pending = new LinkedHashMap<>();
    private Entry<T> active;

    private static final class Entry<T> {
        final Work<T> work;
        int retries;
        long readyAt;
        Entry(String id, T offer) { work = new Work<>(id, offer); }
    }

    void offer(String id, T offer) {
        finish(id);
        pending.put(id, new Entry<>(id, offer));
    }

    Work<T> poll(long now) {
        if (active != null) return null;
        var iterator = pending.values().iterator();
        while (iterator.hasNext()) {
            Entry<T> entry = iterator.next();
            if (entry.retries > 0 && now - entry.readyAt < 0) continue;
            iterator.remove();
            active = entry;
            return entry.work;
        }
        return null;
    }

    Retry busy(String id, long now) {
        if (active == null || !active.work.modelId().equals(id)) return Retry.IGNORED;
        Entry<T> entry = active;
        active = null;
        if (entry.retries == MAX_RETRIES) return Retry.EXHAUSTED;
        entry.readyAt = now + TimeUnit.SECONDS.toNanos(1L << entry.retries++);
        pending.put(id, entry);
        return Retry.QUEUED;
    }

    void finish(String id) {
        pending.remove(id);
        if (active != null && active.work.modelId().equals(id)) active = null;
    }

    String activeModelId() {
        return active == null ? null : active.work.modelId();
    }

    void clear() {
        active = null;
        pending.clear();
    }
}
