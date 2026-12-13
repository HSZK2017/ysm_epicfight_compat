package com.ysmef.compat.model.runtime;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/** Mutable session data, kept separate from compiled model definitions and mesh bindings. */
final class RuntimeEntityStates<T> {
    private static final Set<RuntimeEntityStates<?>> OWNERS = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private static long lastSweep = AnimatorClocks.UNSET_NANOS;
    private static final long SWEEP_NANOS = 15_000_000_000L;
    private static final long TTL_NANOS = 60_000_000_000L;

    private static final class Entry<T> {
        final WeakReference<Object> entity, world;
        final T value;
        long lastUsed;
        Entry(Object entity, Object world, T value, long now) {
            this.entity = new WeakReference<>(entity);
            this.world = new WeakReference<>(world);
            this.value = value;
            this.lastUsed = now;
        }
    }
    private final Map<UUID, Entry<T>> entries = new HashMap<>();

    RuntimeEntityStates() {
        synchronized (OWNERS) { OWNERS.add(this); }
    }

    T get(UUID id, Object entity, Object world, long now, Supplier<T> factory) {
        sweepAll(now); // never acquire OWNERS while holding an individual owner's lock
        synchronized (this) {
            Entry<T> previous = entries.get(id);
            if (previous != null && previous.entity.get() == entity && previous.world.get() == world) {
                previous.lastUsed = now;
                return previous.value;
            }
            T value = factory.get();
            entries.put(id, new Entry<>(entity, world, value, now));
            return value;
        }
    }

    private synchronized void sweep(long now) {
        entries.values().removeIf(entry -> entry.entity.get() == null || entry.world.get() == null
                || AnimatorClocks.isStale(now, entry.lastUsed, TTL_NANOS));
    }

    private static void sweepAll(long now) {
        java.util.List<RuntimeEntityStates<?>> snapshot;
        synchronized (OWNERS) {
            if (!AnimatorClocks.sweepDue(lastSweep, now, SWEEP_NANOS)) return;
            lastSweep = now;
            snapshot = new ArrayList<>(OWNERS);
        }
        snapshot.forEach(owner -> owner.sweep(now));
    }

    static void clearAll() {
        java.util.List<RuntimeEntityStates<?>> snapshot;
        synchronized (OWNERS) {
            snapshot = new ArrayList<>(OWNERS);
            lastSweep = AnimatorClocks.UNSET_NANOS;
        }
        snapshot.forEach(RuntimeEntityStates::clear);
    }

    synchronized void clear() { entries.clear(); }
    synchronized int size() { return entries.size(); }
}
