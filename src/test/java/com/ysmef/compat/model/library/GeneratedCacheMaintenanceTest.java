package com.ysmef.compat.model.library;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.model.GeneratedPack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GeneratedCacheMaintenanceTest {
    @TempDir Path directory;
    private final long now = System.currentTimeMillis();
    private static final String ASSETS = "resourcepack/assets/ysm_epicfight_compat/";

    @Test
    void keepsUnvisitedValidModelsLiveJobsAndFreshFilesWhileCollectingOldOrphans() throws Exception {
        JsonObject manifest = JsonParser.parseString("""
                {"unvisited":{"mesh":"valid","textures":{}}, "deleted":{"mesh":"old","textures":{}}}
                """).getAsJsonObject();
        Path valid = oldFile(ASSETS + "animmodels/entity/valid.json");
        Path deleted = oldFile(ASSETS + "animmodels/entity/old.json");
        Path pending = oldFile(ASSETS + "ysm_runtime/entity/pending.json");
        Path fresh = oldFile(ASSETS + "animmodels/entity/fresh.json");
        GeneratedPack.writeFileAtomic(fresh, "fresh generation".getBytes());
        Path unrelated = oldFile("user-data.json");
        try (var maintenance = new GeneratedCacheMaintenance(directory, () -> manifest,
                () -> Set.of("pending"), Set::of, "unvisited"::equals)) {
            for (int i = 0; i < 30; i++) maintenance.runPass(now, 1); // a cursor must progress across tiny budgets
        }
        assertTrue(Files.exists(valid));
        assertFalse(Files.exists(deleted));
        assertTrue(Files.exists(pending));
        assertTrue(Files.exists(fresh));
        assertTrue(Files.exists(unrelated));
    }

    @Test
    void sidecarsOverrideLegacyReferencesAndInFlightWheelJobsProtectClips() throws Exception {
        Path keep = oldFile(ASSETS + "animmodels/animations/public/pub_keep.json");
        Path orphan = oldFile(ASSETS + "animmodels/animations/public/pub_old.json");
        Path registered = oldFile(ASSETS + "animmodels/animations/public/pub_registered.json");
        Path aggregate = directory.resolve("extra_animation_mappings.json");
        Files.writeString(aggregate, mapping("existing", "pub_old"));
        Path sidecar = oldFile("extra_animation_mappings/current.json");
        Files.writeString(sidecar, mapping("existing", "pub_keep"));
        try (var maintenance = new GeneratedCacheMaintenance(directory, JsonObject::new,
                Set::of, () -> Set.of("pub_registered"), "existing"::equals)) {
            maintenance.runPass(now, 200);
        }
        assertTrue(Files.exists(keep));
        assertFalse(Files.exists(orphan));
        assertTrue(Files.exists(registered));
        Path inFlight = oldFile(ASSETS + "animmodels/animations/public/pub_inflight.json");
        try (var maintenance = new GeneratedCacheMaintenance(directory, JsonObject::new,
                Set::of, () -> null, ignored -> false)) {
            maintenance.runPass(now, 200);
        }
        assertTrue(Files.exists(inFlight));
    }

    @Test
    void invalidMetadataCannotTurnIntoAnEmptyKeepSetAndNewlyLiveOwnersAreRechecked() throws Exception {
        Path protectedFile = oldFile(ASSETS + "animmodels/entity/new_job.json");
        var reads = new AtomicInteger();
        try (var maintenance = new GeneratedCacheMaintenance(directory, JsonObject::new,
                () -> reads.getAndIncrement() == 0 ? Set.of() : Set.of("new_job"), Set::of, ignored -> false)) {
            maintenance.runPass(now, 200);
        }
        assertTrue(Files.exists(protectedFile));
        Files.writeString(directory.resolve("extra_animation_mappings.json"), "broken {");
        try (var maintenance = new GeneratedCacheMaintenance(directory, JsonObject::new,
                Set::of, Set::of, ignored -> false)) {
            assertThrows(RuntimeException.class, () -> maintenance.runPass(now, 200));
        }
        assertTrue(Files.exists(protectedFile));
    }

    @Test
    void clipReuseCannotObserveAFileThatTheCollectorIsAlreadyDeleting() throws Exception {
        Path clip = oldFile(ASSETS + "animmodels/animations/public/pub_race.json");
        var deleting = new CountDownLatch(1);
        var finishDeletion = new CountDownLatch(1);
        var checking = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var deletion = workers.submit(() -> GeneratedPack.deleteCacheFileIfOld(clip, now, () -> {
                deleting.countDown();
                try { assertTrue(finishDeletion.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                return false;
            }));
            assertTrue(deleting.await(5, TimeUnit.SECONDS));
            var reuse = workers.submit(() -> {
                checking.countDown();
                return GeneratedPack.isPublishedFile(clip);
            });
            assertTrue(checking.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> reuse.get(50, TimeUnit.MILLISECONDS));
            finishDeletion.countDown();
            assertTrue(deletion.get(5, TimeUnit.SECONDS));
            assertFalse(reuse.get(5, TimeUnit.SECONDS));
        } finally {
            finishDeletion.countDown();
            workers.shutdownNow();
        }
    }

    private Path oldFile(String relative) throws Exception {
        Path file = directory.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{}");
        Files.setLastModifiedTime(file, FileTime.fromMillis(now - TimeUnit.DAYS.toMillis(10)));
        return file;
    }

    private static String mapping(String model, String template) {
        return "{\"models\":{\"" + model + "\":{\"entries\":[{\"templateId\":\"" + template + "\"}]}}}";
    }
}
