package com.ysmef.compat.network;

import com.ysmef.compat.util.ByteBudget;

/** Network-thread admission; disk offsets are independently checked by the IO owner. */
final class ChunkReceiveWindow {
    record Admission(ByteBudget.Lease lease, boolean abort) {}
    private final ByteBudget queued = new ByteBudget();
    private final long limit;
    private int session;
    private String model;
    private long maximum, total, offset;

    ChunkReceiveWindow(long limit) { this.limit = limit; }

    synchronized void reset(int newSession) {
        session = newSession;
        model = null;
        // Old tasks still own their leases until discarded by the IO thread.
    }

    synchronized void begin(int owner, String modelId, long maxBytes) {
        if (session != owner) return;
        model = modelId;
        maximum = maxBytes;
        total = -1;
        offset = 0;
    }

    synchronized void finish(int owner, String modelId) {
        if (session == owner && modelId.equals(model)) model = null;
    }

    synchronized Admission accept(int owner, String modelId, long start, long size, int bytes) {
        if (session != owner || !modelId.equals(model)) return new Admission(null, false);
        if (total < 0) total = size;
        if (size <= 0 || size > maximum || size != total || start != offset || bytes <= 0
                || bytes > S2CModelChunkPacket.MAX_CHUNK_BYTES || bytes > size - offset) {
            model = null;
            return new Admission(null, true);
        }
        ByteBudget.Lease lease = queued.tryReserve(bytes, limit, 512);
        if (lease == null) {
            model = null;
            return new Admission(null, true);
        }
        offset += bytes;
        return new Admission(lease, false);
    }

    long queuedBytes() { return queued.used(); }
}
