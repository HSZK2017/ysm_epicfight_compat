package com.ysmef.compat.network;

import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ModelDownloadQueueTest {
    @Test
    void moreThanServerQueueCapacityDownloadsWithoutOverlappingRequests() {
        var queue = new ModelDownloadQueue<Integer>();
        for (int i = 0; i < 200; i++) queue.offer("model" + i, i);
        for (int i = 0; i < 200; i++) {
            var next = queue.poll(0);
            assertNotNull(next);
            assertEquals(i, next.offer());
            assertNull(queue.poll(Long.MAX_VALUE), "no second request while the first is active");
            queue.finish(next.modelId());
        }
        assertNull(queue.poll(0));
    }

    @Test
    void busyRetriesBackOffAndStopAfterThreeRetries() {
        var queue = new ModelDownloadQueue<String>();
        queue.offer("a", "hash");
        long now = 0;
        assertNotNull(queue.poll(now));
        for (int retry = 0; retry < 3; retry++) {
            assertEquals(ModelDownloadQueue.Retry.QUEUED, queue.busy("a", now));
            now += TimeUnit.SECONDS.toNanos(1L << retry);
            assertNull(queue.poll(now - 1));
            assertEquals("hash", queue.poll(now).offer());
        }
        assertEquals(ModelDownloadQueue.Retry.EXHAUSTED, queue.busy("a", now));
        assertNull(queue.poll(Long.MAX_VALUE));
    }

    @Test
    void busyModelDoesNotBlockOtherReadyModels() {
        var queue = new ModelDownloadQueue<Integer>();
        queue.offer("a", 1);
        queue.offer("b", 2);
        queue.poll(0);
        queue.busy("a", 0);
        assertEquals("b", queue.poll(0).modelId());
        assertEquals(ModelDownloadQueue.Retry.IGNORED, queue.busy("a", 0));
        queue.finish("a");
        assertNull(queue.poll(0), "finishing a waiting model must not release the active one");
        queue.finish("b");
        assertNull(queue.poll(Long.MAX_VALUE));
    }

    @Test
    void disconnectClearsBothActiveAndWaitingOffers() {
        var queue = new ModelDownloadQueue<Integer>();
        queue.offer("old", 1);
        queue.offer("waiting", 2);
        queue.poll(0);
        queue.clear();
        assertNull(queue.poll(0));
        queue.offer("new", 3);
        assertEquals(3, queue.poll(0).offer());
    }

    @Test
    void busyDoesNotChangeExistingWireOrdinals() {
        assertEquals(0, ModelTransferStatus.AVAILABLE.ordinal());
        assertEquals(6, ModelTransferStatus.FAILED.ordinal());
        assertEquals(7, ModelTransferStatus.BUSY.ordinal());
        assertEquals(ModelTransferStatus.FAILED, ModelTransferStatus.fromOrdinal(255));
    }
}
