package com.ysmef.compat.network;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ModelTransferBackpressureTest {
    @TempDir Path directory;

    @Test
    void realPacketHandlerBoundsRetainedPayloadWhileTheIoWorkerIsBlocked() throws Exception {
        ExecutorService io = (ExecutorService) field("IO");
        ModelTransferClient.clear();
        io.submit(() -> {}).get(5, TimeUnit.SECONDS);
        int session = ((AtomicInteger) field("SESSION")).get();
        String model = "slow-disk";
        Path spool = Files.createFile(directory.resolve("download.part"));
        Class<?> type = Class.forName(ModelTransferClient.class.getName() + "$Incoming");
        var constructor = type.getDeclaredConstructor(String.class, String.class, long.class,
                Path.class, Path.class, OutputStream.class);
        constructor.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String, Object> incoming = (Map<String, Object>) field("INCOMING");
        Object state = constructor.newInstance(model, "", 64L * 1024 * 1024, directory, spool, OutputStream.nullOutputStream());
        io.submit(() -> incoming.put(model, state)).get(5, TimeUnit.SECONDS);
        ChunkReceiveWindow window = (ChunkReceiveWindow) field("RECEIVE");
        window.begin(session, model, 64L * 1024 * 1024);
        CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1);
        io.execute(() -> {
            started.countDown();
            try { resume.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        try {
            int chunk = S2CModelChunkPacket.MAX_CHUNK_BYTES;
            long queuedLimit = 16L * 1024 * 1024;
            for (long offset = 0; offset < queuedLimit + chunk * 4L; offset += chunk) {
                ModelTransferClient.onChunk(model, offset, 64L * 1024 * 1024, new byte[chunk]);
            }
            assertEquals(queuedLimit, window.queuedBytes());
            ModelTransferClient.onChunk("unsolicited", 0, 1000, new byte[1000]);
            assertEquals(queuedLimit, window.queuedBytes());
        } finally {
            resume.countDown();
            io.submit(() -> {}).get(10, TimeUnit.SECONDS);
            ModelTransferClient.drainMainThread();
            assertEquals(0, window.queuedBytes());
            assertFalse(Files.exists(spool));
            ModelTransferClient.clear();
            io.submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
    }

    private static Object field(String name) throws Exception {
        var field = ModelTransferClient.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
}
