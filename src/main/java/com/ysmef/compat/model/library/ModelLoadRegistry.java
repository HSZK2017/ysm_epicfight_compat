package com.ysmef.compat.model.library;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One owner for each model's load phase, replacement mark, accessor and prewarm work. */
final class ModelLoadRegistry<A> {
    enum Phase { LOADING, REGISTERING, READY, FAILED }

    private static final class Entry<A> {
        final int generation;
        Phase phase = Phase.LOADING;
        A accessor;
        boolean replaced, prewarm;
        Entry(int generation) { this.generation = generation; }
    }

    private final Map<String, Entry<A>> entries = new HashMap<>();

    synchronized void begin(String id, int generation) {
        if (entries.containsKey(id)) throw new IllegalStateException("Model already tracked: " + id);
        entries.put(id, new Entry<>(generation));
    }

    synchronized A accessor(String id) {
        Entry<A> entry = entries.get(id);
        return entry != null && entry.phase == Phase.READY ? entry.accessor : null;
    }

    synchronized boolean pending(String id) {
        Entry<A> entry = entries.get(id);
        return entry != null && (entry.phase == Phase.LOADING || entry.phase == Phase.REGISTERING);
    }

    synchronized boolean failed(String id) {
        Entry<A> entry = entries.get(id);
        return entry != null && entry.phase == Phase.FAILED;
    }

    synchronized void queued(String id) {
        Entry<A> entry = entries.get(id);
        if (entry != null && entry.phase == Phase.LOADING) entry.phase = Phase.REGISTERING;
    }

    synchronized void ready(String id, int generation, A accessor) {
        Entry<A> entry = entries.get(id);
        if (entry == null || entry.generation != generation || entry.replaced || !pending(id)) {
            throw new IllegalStateException("Registration without a current load: " + id);
        }
        entry.accessor = accessor;
        entry.phase = Phase.READY;
        entry.prewarm = true;
    }

    synchronized void fail(String id, int generation) {
        Entry<A> entry = entries.computeIfAbsent(id, ignored -> new Entry<>(generation));
        if (entry.generation != generation) return;
        entry.phase = Phase.FAILED;
        entry.prewarm = false;
    }

    synchronized void allowRetry(String id) {
        Entry<A> entry = entries.get(id);
        if (entry != null && entry.phase == Phase.FAILED) {
            if (entry.accessor == null) entries.remove(id);
            else { entry.phase = Phase.READY; entry.prewarm = true; }
        }
    }

    synchronized void cancelPending(String id) {
        if (pending(id)) entries.remove(id);
    }

    synchronized void markReplaced(String id) {
        Entry<A> entry = entries.get(id);
        if (entry != null && pending(id)) entry.replaced = true;
    }

    synchronized boolean consumeReplacement(String id) {
        Entry<A> entry = entries.get(id);
        if (entry == null || !entry.replaced) return false;
        entry.replaced = false;
        return true;
    }

    synchronized A removeAccessor(String id) {
        Entry<A> entry = entries.get(id);
        if (entry == null) return null;
        A accessor = entry.accessor;
        entry.accessor = null;
        entry.prewarm = false;
        if (entry.phase == Phase.READY) entries.remove(id);
        return accessor;
    }

    synchronized String pollPrewarm() {
        for (var item : entries.entrySet()) {
            if (item.getValue().prewarm) {
                item.getValue().prewarm = false;
                return item.getKey();
            }
        }
        return null;
    }

    synchronized List<A> accessors() {
        return entries.values().stream().map(entry -> entry.accessor).filter(java.util.Objects::nonNull).toList();
    }

    synchronized java.util.Set<String> modelIds() { return java.util.Set.copyOf(entries.keySet()); }
    synchronized java.util.Set<String> liveModelIds() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        entries.forEach((id, entry) -> { if (entry.phase != Phase.FAILED || entry.accessor != null) ids.add(id); });
        return java.util.Set.copyOf(ids);
    }

    synchronized void clear() { entries.clear(); }
}
