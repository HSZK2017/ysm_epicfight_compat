package com.ysmef.compat.model;

import com.ysmef.compat.YSMEpicFightCompat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Where the generated resource pack keeps each model's files, and how they are written.
 *
 * <p>The conversion pipeline writes these files and the runtime reads them back, so the layout
 * lives here, below both, rather than on the library that schedules the conversion. The pack
 * root itself belongs to {@link TextureStore}, which also keeps the model textures in it.
 */
public final class GeneratedPack {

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
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
