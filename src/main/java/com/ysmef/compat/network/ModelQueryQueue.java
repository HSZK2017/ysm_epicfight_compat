package com.ysmef.compat.network;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** Connection-local query admission. Mutated on the server thread; workers only read closed. */
final class ModelQueryQueue {
    static final int MAX_MODELS = 512;
    static final long INTERVAL_NANOS = 250_000_000L;
    enum Admission { ACCEPTED, DUPLICATE, FULL }

    private final Set<String> seen = new HashSet<>();
    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private String inFlight;
    private boolean started;
    private long nextStart;
    private volatile boolean closed;

    Admission request(String modelId) {
        if (closed) return Admission.FULL;
        if (seen.contains(modelId)) return Admission.DUPLICATE;
        if (seen.size() >= MAX_MODELS) return Admission.FULL;
        seen.add(modelId);
        return Admission.ACCEPTED;
    }

    /** Only the server can refresh a previously answered model (e.g. a stale download hash). */
    void refresh(String modelId) {
        if (!closed && seen.contains(modelId) && !pending.contains(modelId)) {
            pending.addLast(modelId);
        }
    }

    String poll(long now) {
        if (closed || inFlight != null || pending.isEmpty()
                || (started && now - nextStart < 0)) return null;
        inFlight = pending.removeFirst();
        started = true;
        nextStart = now + INTERVAL_NANOS;
        return inFlight;
    }

    void complete() { inFlight = null; }

    /** Global executor full: retain the request locally for a later tick, without blocking. */
    void retry() {
        if (!closed && inFlight != null && !pending.contains(inFlight)) pending.addFirst(inFlight);
        inFlight = null;
    }

    boolean isClosed() { return closed; }

    void close() {
        closed = true;
        pending.clear();
        seen.clear();
        inFlight = null;
    }
}
