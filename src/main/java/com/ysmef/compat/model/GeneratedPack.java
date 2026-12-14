package com.ysmef.compat.model;

import com.ysmef.compat.YSMEpicFightCompat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Where the generated resource pack keeps each model's files, and how they are written.
 *
 * <p>The conversion pipeline writes these files and the runtime reads them back, so the layout
 * lives here, below both, rather than on the library that schedules the conversion. The pack
 * root itself belongs to {@link TextureStore}, which also keeps the model textures in it.
 */
public final class GeneratedPack {
    private static final Object PUBLICATION_LOCK = new Object();

    /** Check reuse after any collector already deleting the file has finished. */
    public static boolean isPublishedFile(Path file) {
        synchronized (PUBLICATION_LOCK) {
            return Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        }
    }

    /** Disk maintenance shares file publication, never a renderer or model-library lock. */
    public static boolean deleteCacheFileIfOld(Path file, long cutoffMillis,
                                               java.util.function.BooleanSupplier protectedNow) throws IOException {
        synchronized (PUBLICATION_LOCK) {
            if (protectedNow.getAsBoolean() || !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || Files.getLastModifiedTime(file).toMillis() >= cutoffMillis) return false;
            return Files.deleteIfExists(file);
        }
    }

    /** Epic Fight animmodels mesh JSONs (assets/&lt;modid&gt;/animmodels/entity). */
    public static final Path MESH_DIR = TextureStore.PACK_ROOT.resolve("assets").resolve(YSMEpicFightCompat.MODID)
            .resolve("animmodels").resolve("entity");
    /** Runtime script JSONs (bone table + molang animations), one per mesh; per-namespace subdirectories. */
    public static final Path RUNTIME_DIR = TextureStore.PACK_ROOT.resolve("assets").resolve(YSMEpicFightCompat.MODID)
            .resolve("ysm_runtime").resolve("entity");

    private GeneratedPack() {}

    /** modelId -> meshId (sanitized), the name a model's generated files share. */
    public static String meshIdOf(String modelId) {
        return TextureStore.sanitize(modelId);
    }

    /**
     * The runtime script JSON generated for the given mesh id, evaluated by the runtime model at
     * render time.
     */
    public static Path runtimeFile(String meshId) {
        return RUNTIME_DIR.resolve(meshId + ".json");
    }

    /**
     * Write a file atomically (temp file + rename) so a concurrently reading
     * resource reload or cache scan can never observe a half-written file.
     */
    public static void writeFileAtomic(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".write-", ".tmp");
        try {
            Files.write(tmp, bytes);
            moveIntoPlace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Write a JSON tree atomically, streaming straight into the temp file.
     *
     * <p>The old path built the byte form twice - Gson's {@code toJson} returns a String and
     * {@code getBytes} copies it - which for a large model's mesh/runtime JSON adds tens of
     * megabytes of short-lived copies on top of a conversion peak that is already the highest
     * allocation site in the mod. Serializing element by element into the file writer keeps only
     * the tree and the writer buffers.
     */
    public static void writeJsonAtomic(Path target, com.google.gson.JsonElement json) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".write-", ".tmp");
        try {
            try (java.io.Writer writer = Files.newBufferedWriter(tmp, java.nio.charset.StandardCharsets.UTF_8)) {
                new com.google.gson.GsonBuilder().create().toJson(json, writer);
            }
            moveIntoPlace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Private workspace for one model load. The caller owns the publication lock. */
    public static final class StagedFiles implements AutoCloseable {
        private final Path parent;
        private final Map<Path, Path> files = new LinkedHashMap<>();
        private final java.util.Set<Path> removals = new java.util.LinkedHashSet<>();
        private Path directory;

        /** A superseded conversion must leave the current generation's file alone. */
        public void removeOnPublish(Path target) {
            if (files.containsKey(target)) throw new IllegalStateException("Already staged: " + target);
            removals.add(target);
        }

        public StagedFiles() {
            this(TextureStore.PACK_ROOT.resolveSibling("staging"));
        }

        public StagedFiles(Path parent) {
            this.parent = parent;
        }

        public Path stage(Path target) throws IOException {
            if (removals.contains(target)) throw new IllegalStateException("Already removed: " + target);
            if (directory == null) {
                Files.createDirectories(parent);
                directory = Files.createTempDirectory(parent, "model-");
            }
            return files.computeIfAbsent(target, key -> directory.resolve(files.size() + ".part"));
        }

        /** Install the completed files. A failed move prevents publication of the new manifest. */
        public void publish() throws IOException {
            synchronized (PUBLICATION_LOCK) {
                for (Map.Entry<Path, Path> file : files.entrySet()) {
                    if (!Files.isRegularFile(file.getValue())) {
                        throw new IOException("Incomplete staged file: " + file.getKey());
                    }
                    Files.createDirectories(file.getKey().getParent());
                }
                for (Path obsolete : removals) Files.deleteIfExists(obsolete);
                for (Map.Entry<Path, Path> file : files.entrySet()) {
                    moveIntoPlace(file.getValue(), file.getKey());
                }
            }
        }

        @Override
        public void close() {
            if (directory == null) {
                return;
            }
            try (var entries = Files.newDirectoryStream(directory)) {
                for (Path file : entries) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException e) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: could not clean staged files in {}", directory, e);
            }
            try {
                Files.deleteIfExists(directory);
            } catch (IOException e) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: could not remove staging directory {}", directory, e);
            }
            directory = null;
        }
    }

    /** Rename the finished temp file over the target, falling back when atomic move is not supported. */
    private static void moveIntoPlace(Path tmp, Path target) throws IOException {
        synchronized (PUBLICATION_LOCK) {
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
