package com.ysmef.compat.network;

import org.junit.jupiter.api.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ModelQueryQueueTest {
    @Test
    void repeatedPacketsNeverScheduleMoreFileWorkEvenAfterCompletion() {
        ModelQueryQueue queue = new ModelQueryQueue();
        assertEquals(ModelQueryQueue.Admission.ACCEPTED, queue.request("model"));
        queue.refresh("model");
        for (int i = 0; i < 100_000; i++) {
            assertEquals(ModelQueryQueue.Admission.DUPLICATE, queue.request("model"));
        }
        assertEquals("model", queue.poll(0));
        assertNull(queue.poll(Long.MAX_VALUE)); // one outstanding result per connection
        queue.complete();
        assertEquals(ModelQueryQueue.Admission.DUPLICATE, queue.request("model"));
        assertNull(queue.poll(ModelQueryQueue.INTERVAL_NANOS));
    }

    @Test
    void distinctModelsAreBoundedAndDrainWithoutBeingLost() {
        ModelQueryQueue queue = new ModelQueryQueue();
        for (int i = 0; i < ModelQueryQueue.MAX_MODELS; i++) {
            String id = "model-" + i;
            assertEquals(ModelQueryQueue.Admission.ACCEPTED, queue.request(id));
            queue.refresh(id);
        }
        assertEquals(ModelQueryQueue.Admission.FULL, queue.request("overflow"));
        for (int i = 0; i < ModelQueryQueue.MAX_MODELS; i++) {
            assertEquals("model-" + i, queue.poll(i * ModelQueryQueue.INTERVAL_NANOS));
            queue.complete();
        }
        assertNull(queue.poll(Long.MAX_VALUE));
    }

    @Test
    void fastCompletionsCannotExceedFourQueriesPerSecond() {
        ModelQueryQueue queue = new ModelQueryQueue();
        queue.request("a"); queue.refresh("a");
        queue.request("b"); queue.refresh("b");
        assertEquals("a", queue.poll(-100)); // nanoTime may be negative
        queue.complete();
        assertNull(queue.poll(ModelQueryQueue.INTERVAL_NANOS - 101));
        assertEquals("b", queue.poll(ModelQueryQueue.INTERVAL_NANOS - 100));
    }

    @Test
    void serverRefreshSurvivesAnInFlightAnswerAndCoalesces() {
        ModelQueryQueue queue = new ModelQueryQueue();
        queue.request("a"); queue.refresh("a");
        assertEquals("a", queue.poll(0));
        queue.refresh("a"); queue.refresh("a");
        queue.refresh("not-requested");
        queue.complete();
        assertEquals("a", queue.poll(ModelQueryQueue.INTERVAL_NANOS));
        queue.complete();
        assertNull(queue.poll(ModelQueryQueue.INTERVAL_NANOS * 2));
    }

    @Test
    void executorBackpressureRetriesWithoutDroppingTheRequest() {
        ModelQueryQueue queue = new ModelQueryQueue();
        queue.request("a"); queue.refresh("a");
        assertEquals("a", queue.poll(0));
        queue.retry();
        assertNull(queue.poll(1));
        assertEquals("a", queue.poll(ModelQueryQueue.INTERVAL_NANOS));
        queue.complete();
        assertNull(queue.poll(ModelQueryQueue.INTERVAL_NANOS * 2));
    }

    @Test
    void disconnectCancelsQueuedWorkAndReconnectGetsFreshAdmission() {
        ModelQueryQueue old = new ModelQueryQueue();
        old.request("a"); old.refresh("a");
        old.poll(0);
        old.close();
        old.refresh("a"); old.retry(); old.complete();
        assertTrue(old.isClosed());
        assertNull(old.poll(ModelQueryQueue.INTERVAL_NANOS));
        ModelQueryQueue fresh = new ModelQueryQueue();
        assertEquals(ModelQueryQueue.Admission.ACCEPTED, fresh.request("a"));
        assertFalse(fresh.isClosed());
    }

    @Test
    void globalExecutorRejectsOverflowInsteadOfBlockingOrRunningOnServerThread() throws Exception {
        ThreadPoolExecutor executor = ModelTransferServer.createQueryExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            executor.execute(() -> {
                started.countDown();
                try { release.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 64; i++) executor.execute(() -> {});
            assertEquals(64, executor.getQueue().size());
            assertThrows(RejectedExecutionException.class,
                    () -> executor.execute(() -> fail("must never run on the submitting thread")));
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
