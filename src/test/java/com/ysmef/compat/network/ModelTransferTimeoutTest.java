package com.ysmef.compat.network;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the production IO timeout, including actual spool cleanup and main-thread outcome. */
class ModelTransferTimeoutTest {
    @TempDir Path directory;

    @AfterEach
    void cleanup() throws Exception {
        ModelTransferClient.clear();
        io().submit(() -> {}).get(5, TimeUnit.SECONDS);
        ModelTransferClient.setListener(null);
    }

    @Test
    void waitingForFirstChunkTimesOutAndClosesSpool() throws Exception {
        assertTimeoutCleanup(false, 120);
    }

    @Test
    void stalledPartialDownloadTimesOutAndClosesSpool() throws Exception {
        assertTimeoutCleanup(true, 60);
    }

    @Test
    void tickOnlySweepsAnActiveDownloadWhenTheIntervalElapses() throws Exception {
        TrackingOutput output = new TrackingOutput();
        Path spool = seed("expired", output, false);
        Object item = incoming().get("expired");
        var progress = item.getClass().getDeclaredField("lastProgressNanos");
        progress.setAccessible(true);
        progress.setLong(item, System.nanoTime() - TimeUnit.MINUTES.toNanos(3));
        var lastSweep = ModelTransferClient.class.getDeclaredField("lastSweepNanos");
        lastSweep.setAccessible(true);
        long previousSweep = lastSweep.getLong(null);
        try {
            lastSweep.setLong(null, System.nanoTime() - TimeUnit.SECONDS.toNanos(2));
            tickAndWaitForIo();
            assertTrue(Files.exists(spool), "an idle tick must not dispatch a sweep");

            activateDownload("expired", new Object());
            lastSweep.setLong(null, System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
            tickAndWaitForIo();
            assertTrue(Files.exists(spool), "ticks before the next sweep keep the spool");

            lastSweep.setLong(null, System.nanoTime() - TimeUnit.SECONDS.toNanos(2));
            tickAndWaitForIo();
            ModelTransferClient.drainMainThread();
            assertFalse(Files.exists(spool));
            assertTrue(output.closed);
            assertFalse(ModelTransferClient.isResolving("expired"));
        } finally {
            lastSweep.setLong(null, previousSweep);
        }
    }

    private static void tickAndWaitForIo() throws Exception {
        ModelTransferClient.drainMainThread();
        io().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    @Test
    void recentProgressAndOldSessionSweepDoNotAbortDownload() throws Exception {
        TrackingOutput output = new TrackingOutput();
        Path spool = seed("active", output, true);
        int session = ((AtomicInteger) field("SESSION")).get();
        sweep(session - 1, TimeUnit.HOURS.toNanos(1));
        sweep(session, TimeUnit.SECONDS.toNanos(59));
        assertTrue(Files.exists(spool));
        assertFalse(output.closed);
        assertTrue(incoming().containsKey("active"));
    }

    @Test
    void receivingAChunkRestartsTheIdleDeadline() throws Exception {
        TrackingOutput output = new TrackingOutput();
        Path spool = seed("progress", output, true);
        int session = ((AtomicInteger) field("SESSION")).get();
        var append = ModelTransferClient.class.getDeclaredMethod("append", int.class,
                String.class, long.class, long.class, byte[].class);
        append.setAccessible(true);
        io().submit(() -> {
            try { append.invoke(null, session, "progress", 1L, 100L, new byte[]{1}); }
            catch (Exception e) { throw new RuntimeException(e); }
        }).get(5, TimeUnit.SECONDS);
        Object item = incoming().get("progress");
        var progress = item.getClass().getDeclaredField("lastProgressNanos");
        progress.setAccessible(true);
        long updated = progress.getLong(item);
        assertNotEquals(0, updated);
        sweep(session, updated + TimeUnit.SECONDS.toNanos(59));
        assertTrue(Files.exists(spool));
        assertFalse(output.closed);
        sweep(session, updated + TimeUnit.SECONDS.toNanos(60));
        assertTrue(output.closed);
    }

    @Test
    void busyReplyClosesOldSpoolAndRetainsOfferForDelayedRetry() throws Exception {
        TrackingOutput output = new TrackingOutput();
        Path spool = seed("busy", output, false);
        Object offer = new Object();
        var queue = activateDownload("busy", offer);
        ModelTransferClient.onInfo("busy", ModelTransferStatus.BUSY, "", 0, "");
        io().submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertTrue(output.closed);
        assertFalse(Files.exists(spool));
        assertTrue(ModelTransferClient.isResolving("busy"));
        assertNull(ModelTransferClient.unavailableReason("busy"));
        assertNull(queue.poll(0));
        assertSame(offer, queue.poll(Long.MAX_VALUE).offer());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ModelDownloadQueue<Object> activateDownload(String id, Object offer) throws Exception {
        Class<?> phaseType = Class.forName(ModelTransferClient.class.getName() + "$Phase");
        Class<?> stateType = Class.forName(ModelTransferClient.class.getName() + "$State");
        var state = stateType.getDeclaredConstructor(phaseType, String.class, long.class);
        state.setAccessible(true);
        ((Map) field("MODELS")).put(id, state.newInstance(
                Enum.valueOf((Class) phaseType, "DOWNLOADING"), "", 0L));
        ModelDownloadQueue<Object> queue = (ModelDownloadQueue<Object>) field("DOWNLOADS");
        queue.offer(id, offer);
        queue.poll(0);
        return queue;
    }

    private void assertTimeoutCleanup(boolean partial, int seconds) throws Exception {
        TrackingOutput output = new TrackingOutput();
        Path spool = seed("expired", output, partial);
        int session = ((AtomicInteger) field("SESSION")).get();
        sweep(session, TimeUnit.SECONDS.toNanos(seconds));
        ModelTransferClient.drainMainThread();
        assertTrue(output.closed);
        assertFalse(Files.exists(spool));
        assertFalse(incoming().containsKey("expired"));
        assertFalse(ModelTransferClient.isResolving("expired"));
        assertTrue(ModelTransferClient.unavailableReason("expired").contains("timed out"));
    }

    private Path seed(String id, TrackingOutput output, boolean partial) throws Exception {
        Path spool = Files.createTempFile(directory, ".download-", ".part");
        Class<?> type = Class.forName(ModelTransferClient.class.getName() + "$Incoming");
        var constructor = type.getDeclaredConstructor(String.class, String.class, long.class,
                Path.class, Path.class, OutputStream.class);
        constructor.setAccessible(true);
        Object item = constructor.newInstance(id, "0".repeat(64), 100L, directory, spool, output);
        var progress = type.getDeclaredField("lastProgressNanos");
        progress.setAccessible(true);
        progress.setLong(item, 0);
        var received = type.getDeclaredField("received");
        received.setAccessible(true);
        received.setLong(item, partial ? 1 : 0);
        io().submit(() -> {
            try { incoming().put(id, item); } catch (Exception e) { throw new RuntimeException(e); }
        }).get(5, TimeUnit.SECONDS);
        return spool;
    }

    private static void sweep(int session, long now) throws Exception {
        var method = ModelTransferClient.class.getDeclaredMethod("expireIncoming", int.class, long.class);
        method.setAccessible(true);
        io().submit(() -> {
            try { method.invoke(null, session, now); } catch (Exception e) { throw new RuntimeException(e); }
        }).get(5, TimeUnit.SECONDS);
    }

    private static Object field(String name) throws Exception {
        var field = ModelTransferClient.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
    private static ExecutorService io() throws Exception { return (ExecutorService) field("IO"); }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> incoming() throws Exception {
        return (Map<String, Object>) field("INCOMING");
    }
    private static final class TrackingOutput extends OutputStream {
        boolean closed;
        @Override public void write(int value) {}
        @Override public void close() { closed = true; }
    }
}
