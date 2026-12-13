package com.ysmef.compat.util;

/** Non-blocking admission with explicit ownership. Changing a limit never revokes live leases. */
public final class ByteBudget {
    private long used;
    private int reservations;

    public Lease tryReserve(long bytes, long limit) {
        return tryReserve(bytes, limit, Integer.MAX_VALUE);
    }

    /** Count admission also bounds per-task overhead for very small payloads. */
    public synchronized Lease tryReserve(long bytes, long limit, int maximumReservations) {
        if (bytes <= 0 || limit < 0 || bytes > limit || used > limit - bytes
                || reservations >= maximumReservations) return null;
        used += bytes;
        reservations++;
        return new Lease(bytes);
    }

    public synchronized long used() { return used; }

    public final class Lease implements AutoCloseable {
        private final long bytes;
        private boolean closed;

        private Lease(long bytes) { this.bytes = bytes; }

        @Override
        public void close() {
            synchronized (ByteBudget.this) {
                if (closed) return;
                closed = true;
                used -= bytes;
                reservations--;
            }
        }
    }
}
