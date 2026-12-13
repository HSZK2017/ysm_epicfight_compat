package com.ysmef.compat.network;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChunkReceiveWindowTest {
    @Test
    void oneByteSlicesAreAlsoBoundedByTaskCount() {
        ChunkReceiveWindow window = new ChunkReceiveWindow(16L * 1024 * 1024);
        window.begin(0, "model", 1000);
        var accepted = new java.util.ArrayList<ChunkReceiveWindow.Admission>();
        for (int offset = 0; offset < 512; offset++) {
            var admission = window.accept(0, "model", offset, 1000, 1);
            assertNotNull(admission.lease());
            accepted.add(admission);
        }
        assertTrue(window.accept(0, "model", 512, 1000, 1).abort());
        assertEquals(512, window.queuedBytes());
        accepted.forEach(admission -> admission.lease().close());
        assertEquals(0, window.queuedBytes());
    }

    @Test
    void slowDiskIsBoundedAndOnlyOneAbortIsReported() {
        ChunkReceiveWindow window = new ChunkReceiveWindow(8);
        window.begin(0, "model", 100);
        var a = window.accept(0, "model", 0, 20, 4);
        var b = window.accept(0, "model", 4, 20, 4);
        assertNotNull(a.lease());
        assertNotNull(b.lease());
        assertEquals(8, window.queuedBytes());
        assertTrue(window.accept(0, "model", 8, 20, 4).abort());
        assertFalse(window.accept(0, "model", 8, 20, 4).abort());
        a.lease().close();
        b.lease().close();
        assertEquals(0, window.queuedBytes());
    }

    @Test
    void unknownModelInvalidOffsetAndOldSessionAreCheckedBeforeEnqueue() {
        ChunkReceiveWindow window = new ChunkReceiveWindow(8);
        assertNull(window.accept(0, "unsolicited", 0, 10, 4).lease());
        window.begin(0, "model", 100);
        var accepted = window.accept(0, "model", 0, 10, 4);
        assertTrue(window.accept(0, "model", 0, 10, 4).abort());
        window.reset(1);
        window.begin(0, "obsolete", 100);
        assertNull(window.accept(0, "obsolete", 0, 10, 4).lease());
        assertEquals(4, window.queuedBytes(), "connection reset cannot forgive still-live byte arrays");
        accepted.lease().close();
        window.begin(1, "fresh", 100);
        var fresh = window.accept(1, "fresh", 0, 10, 4);
        assertNotNull(fresh.lease());
        fresh.lease().close();
    }
}
