package com.ysmef.compat.model.library;

import com.ysmef.compat.model.GeneratedPack;
import com.ysmef.compat.ysm.ServerModelOverlay;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ModelFilePublicationTest {
    @TempDir Path directory;

    @Test
    void lateConversionCannotOverwriteFilesFromTheNewGeneration() throws Exception {
        String modelId = "test-staged-publication";
        Path source = Files.createDirectories(directory.resolve(modelId));
        Path meshes = directory.resolve("meshes");
        Path runtimes = directory.resolve("runtimes");
        Path staging = directory.resolve("staging");
        var converter = new YsmModelConverter(meshes, runtimes);
        var cache = new GeneratedModelCache(meshes, runtimes);
        var field = YSMMeshLibrary.class.getDeclaredField("LOAD_GENERATION");
        field.setAccessible(true);
        AtomicInteger generation = (AtomicInteger) field.get(null);
        int oldGeneration = generation.get();
        ServerModelOverlay.activate(modelId, directory);
        try (var oldFiles = new GeneratedPack.StagedFiles(staging);
             var newFiles = new GeneratedPack.StagedFiles(staging)) {
            Files.writeString(source.resolve("ysm.json"), """
                    {"files":{"player":{"model":{"main":"body.json"}}}}
                    """);
            writeGeometry(source, 4);
            var old = converter.convertModel(modelId, oldFiles);
            assertNotNull(old);
            Path mesh = meshes.resolve(old.meshId() + ".json");
            Path runtime = runtimes.resolve(old.meshId() + ".json");
            assertFalse(Files.exists(mesh));
            assertFalse(Files.exists(runtime));

            // The old worker has prepared its outputs but has not reached the publication gate.
            int newGeneration = generation.incrementAndGet();
            writeGeometry(source, 8);
            var fresh = converter.convertModel(modelId, newFiles);
            assertNotNull(fresh);
            assertNotEquals(old.meshHash(), fresh.meshHash());
            synchronized (YSMMeshLibrary.class) {
                assertTrue(YSMMeshLibrary.publishIfCurrent(modelId, newGeneration, newFiles));
                assertFalse(YSMMeshLibrary.publishIfCurrent(modelId, oldGeneration, oldFiles));
            }
            assertTrue(cache.verifyModelOutputs(YsmModelManifestEntry.from(fresh)));
            assertFalse(cache.verifyModelOutputs(YsmModelManifestEntry.from(old)));
        } finally {
            ServerModelOverlay.deactivate(modelId);
            generation.set(oldGeneration);
        }
        try (var files = Files.list(staging)) {
            assertEquals(0, files.count(), "both installed and rejected batches release their staging directories");
        }
    }

    @Test
    void incompleteBatchDoesNotReplaceAnExistingFile() throws IOException {
        Path mesh = directory.resolve("existing.json");
        Files.writeString(mesh, "previous");
        try (var staged = new GeneratedPack.StagedFiles(directory.resolve("staging"))) {
            Files.writeString(staged.stage(mesh), "next");
            staged.stage(directory.resolve("unwritten.json"));
            assertThrows(IOException.class, staged::publish);
            assertEquals("previous", Files.readString(mesh));
        }
    }

    private static void writeGeometry(Path model, int width) throws IOException {
        Files.writeString(model.resolve("body.json"), """
                {"format_version":"1.12.0","minecraft:geometry":[{
                  "description":{"identifier":"geometry.test","texture_width":64,"texture_height":64},
                  "bones":[{"name":"Body","pivot":[0,0,0],
                    "cubes":[{"origin":[0,0,0],"size":[%d,4,4],"uv":[0,0]}]}]
                }]}
                """.formatted(width));
    }
}
