package com.ysmef.compat.model.library;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.config.YSMCompatConfig;
import com.ysmef.compat.model.GeneratedPack;
import com.ysmef.compat.model.MeshReleaser;
import com.ysmef.compat.model.TextureStore;
import com.ysmef.compat.model.YSMMesh;
import com.ysmef.compat.model.library.GeneratedModelCache;
import com.ysmef.compat.model.library.ManifestStore;
import com.ysmef.compat.model.library.YsmModelConverter;
import com.ysmef.compat.model.library.YsmModelConverter.ModelResult;
import com.ysmef.compat.model.library.YsmModelConverter.TextureEntry;
import com.ysmef.compat.model.library.YsmExtraAnimationLibrary;
import com.ysmef.compat.model.library.YsmModelManifestEntry;
import com.ysmef.compat.model.runtime.YSMRuntimeModel;
import com.ysmef.compat.ysm.YsmModelPackage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.resources.ResourceLocation;
import yesman.epicfight.api.client.model.Meshes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Central registry of generated Epic Fight base meshes for YSM models.
 *
 * Models are converted lazily (OpenYSM-style): nothing is converted at startup.
 * The first mesh lookup for a model (see ensureModel / findMesh) either restores
 * the model's previous conversion results from the per-model manifest + texture
 * cache (verified by content hashes), or submits the conversion of just that
 * model to a background pool. Until the conversion finishes the mesh selector
 * falls back to Epic Fight's default biped mesh.
 *
 * The generated resource pack folder (config/ysm_epicfight_compat/resourcepack,
 * registered as a client resource pack, see YSMCompatClientEvents) is a live
 * PathPackResources: mesh JSONs written after the pack repository was built are
 * picked up by Epic Fight's on-demand mesh loader without a resource reload.
 *
 * Per-model integrity (manifest.json):
 * - two-tiered source fingerprints (cheap metadata sig, confirmed against the
 *   content sig on mismatch) detect model file changes, including "/ysm model
 *   reload"; a metadata-only rewrite (mtime/encryption refresh) updates the sig
 *   in place without re-converting
 * - every converted output (mesh JSON, runtime JSON, cached texture bytes) is
 *   hashed into the manifest at generation time and re-verified on disk before
 *   the cache is trusted, so a broken/stale cache forces a re-conversion
 *   instead of being trusted forever (the cause of permanently missing faces)
 *
 * Textures of the model packages are registered in the texture manager under
 * our own resource locations so Epic Fight can render the mesh with the YSM
 * model's texture regardless of the (obfuscated) YSM texture registry.
 */
public class YSMMeshLibrary {

    private static final Path CONFIG_ROOT = Paths.get("config", "ysm_epicfight_compat");
    /** Mesh JSON output dir inside the generated pack (layout in GeneratedPack). */
    private static final Path MESH_DIR = GeneratedPack.MESH_DIR;
    /** Runtime script JSON output dir inside the generated pack. */
    private static final Path RUNTIME_DIR = GeneratedPack.RUNTIME_DIR;
    private static final GeneratedModelCache MODEL_CACHE = new GeneratedModelCache(MESH_DIR, RUNTIME_DIR);
    private static final YsmModelConverter MODEL_CONVERTER = new YsmModelConverter(MESH_DIR, RUNTIME_DIR);

    /**
     * Bumped whenever the conversion algorithm or the manifest format changes
     * in a way that invalidates previously generated meshes (forces a one-time
     * full regeneration).
     *
     * 5: binary animation length is now converted ticks -> seconds (YsmBinaryReader),
     *    which changes the runtime JSON output of converted models.
     * 6: the runtime JSON gains the optional "camera" section (RealCamera bind
     *    target UVs, see YsmCameraTargetSolver).
     * 7: the camera solver restricts the front-face candidates to the eyes
     *    bone's ancestor chain (variant head subtrees are collapsed in the
     *    default form), which changes the "camera" UVs of affected models.
     * 8: the upward side face is flipped to the opposite side of the head
     *    (the right-side choice rendered the view upside-down), and the
     *    "camera" section gains the bind-space eyes position + face normals
     *    (consumed by the RealCamera API bind function for non-battle mode).
     * 9: the "camera" UVs are nudged off UV regions shared with
     *    differently-facing quads of other parts (RealCamera's probe resolves
     *    a UV to the first captured triangle containing it, so an overlapped
     *    point could bind to a hair quad instead of the head's side face).
     * 10: the camera solver's front-face pick is restricted to quads near the
     *    head box (accessories parented under the eyes bone, e.g. a magic
     *    circle blocks ahead, no longer win the area contest), and the
     *    reported eyes position is scaled by the model package's width/height
     *    scales (matching the converted mesh).
     * 11: the joint mapper's name normalization strips YSM's "_Default"
     *    default-form suffix (e.g. the momo wine fox's "RightArm_Default"),
     *    so default-form bones are marked directly-mapped in the runtime JSON
     *    and drive their joint (previously unmapped decorations).
     */
    private static final ModelLoadRegistry<Meshes.MeshAccessor<YSMMesh>> MODELS = new ModelLoadRegistry<>();

    private static final GeneratedCacheMaintenance MAINTENANCE = new GeneratedCacheMaintenance(CONFIG_ROOT,
            ManifestStore::snapshot, MODELS::liveModelIds, YsmExtraAnimationLibrary::liveTemplateIds,
            YsmModelPackage::existsLocally);
    private static final ExecutorService MAINTENANCE_WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ysm-ef-cache-maintenance");
        thread.setDaemon(true);
        return thread;
    });
    private static final java.util.concurrent.atomic.AtomicBoolean MAINTENANCE_PENDING = new java.util.concurrent.atomic.AtomicBoolean();
    private static long lastMaintenanceNanos = Long.MIN_VALUE;

    /** Tick only schedules work; it never scans files or acquires the publication lock. */
    public static void maintainDiskCache() {
        long now = System.nanoTime();
        if (lastMaintenanceNanos != Long.MIN_VALUE && now - lastMaintenanceNanos < 60_000_000_000L) return;
        if (!MAINTENANCE_PENDING.compareAndSet(false, true)) return;
        lastMaintenanceNanos = now;
        MAINTENANCE_WORKER.execute(() -> {
            try {
                MAINTENANCE.runPass(System.currentTimeMillis(), 512);
            } catch (Exception e) {
                MAINTENANCE.close();
                YSMEpicFightCompat.LOGGER.debug("YSM-EF Compat: cache maintenance postponed", e);
            } finally {
                MAINTENANCE_PENDING.set(false);
            }
        });
    }

    /**
     * EF accessor registrations queued by worker threads and executed on the
     * render thread: Epic Fight's {@code Meshes.ACCESSORS} is a plain HashMap
     * (Meshes.java:40), so {@code MeshAccessor.create} (which writes it) must
     * never run off the render thread - a concurrent put can corrupt the table
     * while EF's own render-thread code reads it. Workers therefore construct
     * nothing and enqueue (modelId, meshId, generation); the render thread
     * drains the queue in {@link #ensureModel} and registers the accessors.
     */
    private record PendingMeshRegistration(String modelId, String meshId, int generation) {}

    private static final java.util.Queue<PendingMeshRegistration> PENDING_MESH_REGISTRATIONS =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * Models whose mesh JSON was just registered but not yet instantiated
     * (accessor.get() = JSON parse + SkinnedMesh build + compute setup, the
     * first-draw hitch). Drained by {@link #prewarmMeshes()} on the client
     * tick with a small time budget per tick, so the first time the player
     * actually SEES the model, its mesh already exists.
     */
    private static final long PREWARM_BUDGET_NANOS = 8_000_000L;

    /** In-memory usage and instantiated-mesh bookkeeping; no GL operations live in this owner. */
    private static final YsmModelResidency RESIDENCY = new YsmModelResidency();

    /**
     * Invalidated by {@link #invalidateAll()}: in-flight lazy conversions of the
     * previous generation must not register their (possibly stale) results after
     * a model reload - the on-disk outputs stay valid and are re-verified by the
     * next lookup, but the in-memory registration is dropped.
     */
    private static final java.util.concurrent.atomic.AtomicInteger LOAD_GENERATION = new java.util.concurrent.atomic.AtomicInteger();

    // A "textureRL string -> translucent" map used to live here. Nothing ever read or wrote it: the
    // live one is TextureStore's, which is also keyed by the resource location's string. A field that
    // no code touches cannot be wrong, which is exactly why it is worth deleting - the next reader
    // otherwise has to prove that for themselves.

    /** Background conversion pool (model decryption + mesh writing are pure CPU work). */
    private static final ExecutorService LAZY_POOL = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())), runnable -> {
                Thread thread = new Thread(runnable, "ysm-ef-lazy");
                thread.setDaemon(true);
                return thread;
            });

    /**
     * Render-path resource releasers (GPU/CPU/Iris skinning), registered by the
     * implementing classes' static initializers. Using the interface keeps this
     * class (and TextureStore) free of gpu/cpu package imports - the model
     * &lt;-&gt; gpu/cpu package cycle is broken at the resource-release edge.
     * Copy-on-write: registrations (class loads) and the render-thread
     * iteration never contend.
     */
    private static final java.util.List<MeshReleaser> RELEASERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    public static synchronized void registerMeshReleaser(MeshReleaser releaser) {
        if (!RELEASERS.contains(releaser)) {
            RELEASERS.add(releaser);
        }
    }

    /** Release one mesh across every registered render path (render thread). */
    static void releaseMeshAcrossPaths(YSMMesh mesh) {
        for (MeshReleaser releaser : RELEASERS) {
            try {
                releaser.disposeMesh(mesh);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Release every mesh resource across every registered render path (render thread). */
    private static void disposeAllPaths() {
        for (MeshReleaser releaser : RELEASERS) {
            try {
                releaser.disposeAll();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * ModernYSM-style peak-memory control (preparedModelSlots): at most this
     * many model conversions run at once - each conversion holds the decrypted
     * package plus the parsed geometry/mesh arrays in memory, so converting
     * several large models simultaneously could spike RAM by hundreds of MB.
     * Further conversions queue on the pool instead of running concurrently.
     */
    private static final java.util.concurrent.Semaphore CONVERSION_SLOTS = new java.util.concurrent.Semaphore(2);

    /**
     * The resource pack root that should be registered as a client resource pack.
     */
    public static Path getPackRoot() {
        return TextureStore.getPackRoot();
    }

    /**
     * Register raw texture bytes (PNG/JPEG or raw RGBA with accompanying info)
     * under our own resource location, ready for on-demand upload to the texture
     * manager (see ensureTextureUploaded).
     *
     * @param relativePath path inside our textures/ space (without .png)
     * @param data         encoded image bytes
     * @return the resource location the bytes were registered under
     */
    public static ResourceLocation registerTextureBytes(String relativePath, byte[] data) {
        return TextureStore.registerTextureBytes(relativePath, data);
    }

    /**
     * The shared path prefix of every generated texture of a model
     * ("textures/<model>/"). RealCamera bind targets use it as the textureId
     * matcher: it matches all texture variants of the model (the UV layout is
     * per-model, the captured texture id is "...:textures/<model>/<tex>.png").
     */
    public static String textureIdPrefixOf(String modelId) {
        return TextureStore.textureIdPrefixOf(modelId);
    }

    /**
     * Ensure the generated resource pack skeleton exists (called before the pack
     * repository is built).
     */
    public static void preparePackFolder() {
        TextureStore.preparePackFolder();
        try {
            Files.createDirectories(MESH_DIR);
            Files.createDirectories(RUNTIME_DIR);
        } catch (IOException e) {
            YSMEpicFightCompat.LOGGER.error("YSM-EF Compat: failed to prepare generated pack folder", e);
        }
    }

    /**
     * Ensure the converted mesh for one YSM model is generated and registered.
     * Called lazily from the mesh selection path on the render thread:
     *
     * - already registered -> true
     * - previously failed / currently converting or restoring -> false
     *   (Epic Fight biped fallback)
     * - manifest entry present -> the on-disk cache is verified and the model
     *   restored on the background pool; false until it is registered
     * - missing or outdated -> the conversion is submitted to the background
     *   pool and false is returned; the mesh becomes available from the next
     *   frame on
     *
     * Returns true when the mesh accessor is available for {@link #findMesh}.
     *
     * Caching is per model (OpenYSM-style lazy loading - nothing is converted at
     * startup): the manifest entry carries two-tiered source fingerprints (a
     * cheap metadata sig guarding the common case, confirmed against the content
     * sig on mismatch, so a metadata-only rewrite like YSM's re-encryption
     * refresh updates the sig in place without re-converting) plus the output
     * integrity hashes (mhash/rhash per model, hash per texture) verified on
     * disk before the cache is trusted.
     */
    public static synchronized boolean ensureModel(String modelId) {
        // Register conversions finished on worker threads. Must run on the
        // render thread (EF's ACCESSORS HashMap), and inside the class lock so
        // the model entry transitions (REGISTERING -> READY) are atomic for
        // the check below.
        drainPendingMeshRegistrations();
        if (MODELS.accessor(modelId) != null) {
            preloadRuntimeAsync(modelId);
            RESIDENCY.touch(modelId);
            trimIfNeeded();
            return MODELS.accessor(modelId) != null;
        }
        if (MODELS.failed(modelId) || MODELS.pending(modelId)) {
            return false;
        }

        // The manifest lookup, source probe and output verification all belong to the worker.
        int generation = LOAD_GENERATION.get();
        MODELS.begin(modelId, generation);
        LAZY_POOL.submit(() -> loadModelAsync(modelId, generation));
        return false;
    }

    /** Models whose missing source was already reported; cleared when the source may have appeared. */
    private static final Set<String> MISSING_REPORTED = ConcurrentHashMap.newKeySet();

    /**
     * Say once per model that its package is not on this machine, and what that means.
     *
     * <p>This used to be silent: the model was marked failed and everyone wearing it rendered as the
     * Epic Fight default model in battle mode, with nothing in the log pointing at the cause. While
     * the server is still answering or sending the model nothing is reported yet; the transfer
     * settling re-triggers this check (see {@link #onModelAvailabilityChanged}).
     */
    private static void reportMissingSource(String modelId) {
        // Covers every caller (players and maids alike), not only the synced player selections.
        com.ysmef.compat.network.ModelTransferClient.requestIfNeeded(modelId);
        if (com.ysmef.compat.network.ModelTransferClient.isResolving(modelId)) {
            return;
        }
        if (!MISSING_REPORTED.add(modelId)) {
            return;
        }
        String reason = com.ysmef.compat.network.ModelTransferClient.unavailableReason(modelId);
        if (reason != null) {
            YSMEpicFightCompat.LOGGER.warn(
                    "YSM-EF Compat: YSM model '{}' is not on this machine and the server cannot send it ({}); players "
                            + "wearing it render as the Epic Fight default model in battle mode. Copy it from the "
                            + "server's config/yes_steve_model into this client's config/yes_steve_model to fix it",
                    modelId, reason);
        } else {
            YSMEpicFightCompat.LOGGER.warn(
                    "YSM-EF Compat: YSM model '{}' is not on this machine (looked in config/yes_steve_model/"
                            + "builtin, built, custom and auth); players wearing it render as the Epic Fight default "
                            + "model in battle mode. A server running this mod with modelTransfer enabled sends it "
                            + "automatically; otherwise copy it from the server's config/yes_steve_model", modelId);
        }
    }

    /**
     * Models whose source was replaced while a restore or conversion of the old source was in
     * flight: that work's result is dropped at its next checkpoint (worker lock or render-thread
     * drain), whichever it reaches first. Per model, unlike {@link #LOAD_GENERATION}, so a download
     * finishing does not throw away every other model's conversion.
     */

    /**
     * Render thread: the transfer settled for {@code modelId}, or its source changed between this
     * machine's copy and a copy from the server.
     *
     * <p>The model is no longer treated as failed, so the next lookup resolves it again (and reports
     * it once more if it is still missing, now with the server's reason). When the source was
     * replaced, the loaded mesh is dropped as well: it was converted from the other copy. The next
     * lookup re-verifies the manifest entry against the new source; a copy is only ever swapped in
     * when its content differs, so the content fingerprint no longer matches and the model is
     * re-converted.
     */
    public static synchronized void onModelAvailabilityChanged(String modelId, boolean sourceReplaced) {
        MODELS.allowRetry(modelId);
        MISSING_REPORTED.remove(modelId);
        if (!sourceReplaced) {
            return;
        }
        YsmExtraAnimationLibrary.invalidateModel(modelId);
        if (MODELS.pending(modelId)) {
            // The in-flight work clears its own pending mark when it drops its result; clearing it
            // here would let the next lookup start a second conversion alongside it.
            MODELS.markReplaced(modelId);
        }
        if (!evictModel(modelId)) {
            // Not loaded, but a restore may already have registered (and uploaded) the old copy's
            // textures under the same locations the new copy will use.
            TextureStore.releaseTexturesOfModel(modelId);
            YSMRuntimeModel.invalidate(modelId);
        }
    }

    private static void loadModelAsync(String modelId, int generation) {
        if (generation != LOAD_GENERATION.get()) {
            return;
        }
        try {
            JsonObject modelEntry = ManifestStore.entry(modelId);
            if (modelEntry != null && restoreModelAsync(modelId, modelEntry, generation)) {
                return;
            }
            if (YsmModelPackage.existsLocally(modelId)) {
                convertModelAsync(modelId, generation);
                return;
            }
            synchronized (YSMMeshLibrary.class) {
                if (discardStaleLoad(modelId, generation)) {
                    return;
                }
                MODELS.cancelPending(modelId);
                MODELS.fail(modelId, generation);
            }
            net.minecraft.client.Minecraft.getInstance().execute(() -> {
                if (generation == LOAD_GENERATION.get() && MODELS.failed(modelId)) {
                    reportMissingSource(modelId);
                }
            });
        } catch (Exception e) {
            synchronized (YSMMeshLibrary.class) {
                if (!discardStaleLoad(modelId, generation)) {
                    MODELS.cancelPending(modelId);
                    MODELS.fail(modelId, generation);
                }
            }
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: model lookup failed for '{}'", modelId, e);
        }
    }

    /**
     * Worker: verify the on-disk cache outputs of one model against the
     * manifest and register the mesh from the verified cache (no decryption
     * involved). Falls back to a full conversion when the cache does not
     * verify (stale, broken or partially removed outputs).
     */
    private static boolean restoreModelAsync(String modelId, JsonObject modelEntry, int generation) throws IOException {
        JsonElement originalSignature = modelEntry.get("sig");
        if (!MODEL_CACHE.fingerprintMatches(modelId, modelEntry) || !MODEL_CACHE.verifyModelOutputs(modelEntry)) {
            return false;
        }
        // Reads and decoding happen before taking the library lock. Missing or
        // legacy pack textures are staged and published alongside registration.
        try (GeneratedPack.StagedFiles staged = new GeneratedPack.StagedFiles()) {
            Map<String, byte[]> textureBytes = new HashMap<>();
            for (Map.Entry<String, JsonElement> texEntry : modelEntry.getAsJsonObject("textures").entrySet()) {
                JsonObject tex = texEntry.getValue().getAsJsonObject();
                ResourceLocation rl = ResourceLocation.parse(tex.get("rl").getAsString());
                byte[] bytes = TextureStore.readTextureCache(rl);
                if (bytes == null) {
                    return false;
                }
                textureBytes.put(texEntry.getKey(), bytes);
                int format = tex.has("fmt") ? tex.get("fmt").getAsInt() : 0;
                // Old WebP/AVIF pack copies may be blank; regenerate those even if present.
                TextureStore.stagePackTexture(staged, rl, bytes, format != 0
                        ? new int[]{tex.has("w") ? tex.get("w").getAsInt() : 0,
                        tex.has("h") ? tex.get("h").getAsInt() : 0, format} : null,
                        format == 4 || format == 5 || TextureStore.isRiffWebp(bytes) || TextureStore.isFtypAvif(bytes));
            }
            synchronized (YSMMeshLibrary.class) {
                if (!publishIfCurrent(modelId, generation, staged)) {
                    return true;
                }
                if (registerFromCache(modelId, modelEntry, textureBytes)) {
                    if (!originalSignature.equals(modelEntry.get("sig"))) {
                        ManifestStore.update(modelId, modelEntry);
                    }
                    YsmExtraAnimationLibrary.ensureConvertedAsync(modelId);
                    return true;
                }
            }
        }
        // Keep ownership of the pending mark when the same job falls back to conversion.
        return false;
    }

    /** Called with the library lock held through publication and registration. */
    static boolean publishIfCurrent(String modelId, int generation, GeneratedPack.StagedFiles staged) throws IOException {
        assert Thread.holdsLock(YSMMeshLibrary.class);
        if (discardStaleLoad(modelId, generation)) {
            return false;
        }
        staged.publish();
        return true;
    }

    /** Called under the library lock. Old generations cannot clear a new job's mark. */
    private static boolean discardStaleLoad(String modelId, int generation) {
        if (generation != LOAD_GENERATION.get()) {
            return true;
        }
        if (MODELS.consumeReplacement(modelId)) {
            MODELS.cancelPending(modelId);
            return true;
        }
        return false;
    }

    /**
     * Render-thread only: register accessors queued by worker threads. Epic
     * Fight's {@code Meshes.ACCESSORS} is a plain HashMap, so
     * {@code MeshAccessor.create} (which writes it) must run on the same thread
     * that reads it (the render thread). Stale registrations from a previous
     * load generation are dropped.
     *
     * Called from {@link #ensureModel} (render thread, class lock held); the
     * worker side keeps the entry pending until this method registers the
     * model, so no duplicate conversion can be scheduled in between.
     */
    private static void drainPendingMeshRegistrations() {
        if (!RenderSystem.isOnRenderThread()) {
            return;
        }
        PendingMeshRegistration registration;
        while ((registration = PENDING_MESH_REGISTRATIONS.poll()) != null) {
            if (registration.generation() != LOAD_GENERATION.get() || !MODELS.pending(registration.modelId())) {
                // stale result of a previous load generation: drop, never register
                continue;
            }
            if (MODELS.consumeReplacement(registration.modelId())) {
                // converted or restored from the source that was just replaced; the textures it
                // registered belong to that source too
                TextureStore.releaseTexturesOfModel(registration.modelId());
                YSMRuntimeModel.invalidate(registration.modelId());
                MODELS.cancelPending(registration.modelId());
                continue;
            }
            try {
                Meshes.MeshAccessor<YSMMesh> accessor = Meshes.MeshAccessor.create(
                        YSMEpicFightCompat.MODID, "entity/" + registration.meshId(),
                        (loader) -> loader.loadSkinnedMesh(YSMMesh::new));
                MODELS.ready(registration.modelId(), registration.generation(), accessor);
                RESIDENCY.touch(registration.modelId());
                // Schedule the mesh instantiation for a later client tick (see
                // prewarmMeshes) so the first actual draw does not pay the
                // JSON-parse + mesh-build cost on the render thread.
            } catch (Throwable t) {
                MODELS.fail(registration.modelId(), registration.generation());
                YSMEpicFightCompat.LOGGER.warn(
                        "YSM-EF Compat: failed to register converted mesh for '{}'", registration.modelId(), t);
            } finally {
                MODELS.cancelPending(registration.modelId());
            }
        }
        trimIfNeeded();
    }

    /** Worker: convert one model off-thread and merge the result under the lock. */
    private static void convertModelAsync(String modelId, int generation) {
        // A large binary package needs both slots: its decode peak is hundreds of megabytes, and
        // two of those in parallel were the GiB-scale transient the performance audit measured by
        // arithmetic. Small models keep converting two at a time.
        int permits = conversionPermitsFor(modelId);
        try {
            CONVERSION_SLOTS.acquire(permits);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            synchronized (YSMMeshLibrary.class) {
                if (!discardStaleLoad(modelId, generation)) {
                    MODELS.cancelPending(modelId);
                }
            }
            return;
        }
        try (GeneratedPack.StagedFiles staged = new GeneratedPack.StagedFiles()) {
            synchronized (YSMMeshLibrary.class) {
                if (discardStaleLoad(modelId, generation)) {
                    return;
                }
            }
            YsmModelPackage pkg = YsmModelPackage.load(modelId);
            ModelResult result = MODEL_CONVERTER.convertModel(pkg, staged);
            Object wheelTicket = null;
            synchronized (YSMMeshLibrary.class) {
                if (result != null) {
                    if (!publishIfCurrent(modelId, generation, staged)) {
                        return;
                    }
                    // Registration is queued (see PendingMeshRegistration); the
                    // accessor publication and entry transition are done by
                    // drainPendingMeshRegistrations on the render thread.
                    registerModelResult(result);
                    wheelTicket = YsmExtraAnimationLibrary.beginReconversion(modelId);
                } else if (!discardStaleLoad(modelId, generation)) {
                    MODELS.fail(modelId, generation);
                    MODELS.cancelPending(modelId);
                }
            }
            if (wheelTicket != null) {
                // Sample wheels only after the base job was accepted, using the same package.
                YsmExtraAnimationLibrary.convertPublishedModel(pkg, wheelTicket);
            }
        } catch (Throwable t) {
            synchronized (YSMMeshLibrary.class) {
                if (!discardStaleLoad(modelId, generation)) {
                    MODELS.fail(modelId, generation);
                    MODELS.cancelPending(modelId);
                }
            }
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: lazy mesh conversion failed for '{}'", modelId, t);
        } finally {
            CONVERSION_SLOTS.release(permits);
        }
    }

    /** Package size above which one conversion takes both slots; see {@link #conversionPermitsFor}. */
    private static final long LARGE_BINARY_PACKAGE_BYTES = 32L * 1024L * 1024L;

    /**
     * How many conversion slots one model should hold: one normally, both for a binary package
     * large enough that its in-memory decode peak (encrypted + decrypted payload, decompression
     * buffers) is substantial. Deliberately keyed on the on-disk file size, which is a cheap stat
     * on the worker thread, rather than on a decompressed size that is only known after decoding.
     */
    private static int conversionPermitsFor(String modelId) {
        YsmModelPackage.Located located = YsmModelPackage.locateLocal(modelId);
        if (located == null || !located.binary()) {
            return 1;
        }
        try {
            return Files.size(located.path()) > LARGE_BINARY_PACKAGE_BYTES ? 2 : 1;
        } catch (IOException ignored) {
            return 1;
        }
    }

    /**
     * ModernYSM-style LRU eviction: when more models are loaded than the config
     * cap, release the least-recently-used ones (GPU buffers, textures, compiled
     * scripts). The next lookup re-registers them from the verified on-disk
     * cache without re-converting. GL/texture calls require the render thread,
     * so eviction is skipped when called from a worker (the next render-thread
     * lookup trims).
     */
    private static void trimIfNeeded() {
        int cap = YSMCompatConfig.LAZY_MODEL_CACHE_SIZE.get();
        if (!RenderSystem.isOnRenderThread()) return;
        long byteLimit = YSMCompatConfig.MODEL_CACHE_MIB.get() * 1024L * 1024L;
        synchronized (YSMMeshLibrary.class) {
            int evicted = 0;
            String victim;
            while ((victim = RESIDENCY.claimEviction(cap, byteLimit, TextureStore::estimatedModelBytes,
                    modelId -> MODELS.pending(modelId) || MODELS.failed(modelId))) != null) {
                if (evictModel(victim)) {
                    evicted++;
                }
            }
            if (evicted > 0) {
                YSMEpicFightCompat.LOGGER.debug("YSM-EF Compat: evicted {} LRU models ({} loaded, cap {})",
                        evicted, RESIDENCY.trackedCount(), cap);
            }
        }
    }

    /**
     * Release everything of one model (mesh GL resources, uploaded textures,
     * compiled runtime scripts) and forget its registrations, so the next lookup
     * re-registers it from the verified cache. Returns true when something was
     * released. The loaded mesh is also removed from Epic Fight's own private
     * mesh cache (see {@link #takeFromEfMeshCache}) - it has no public removal
     * API, so without this every evicted mesh instance (potentially several MB
     * of vertex arrays) would stay referenced there until the next resource
     * reload.
     */
    private static boolean evictModel(String modelId) {
        Meshes.MeshAccessor<YSMMesh> accessor = MODELS.removeAccessor(modelId);
        RESIDENCY.forget(modelId);
        if (accessor == null) {
            return false;
        }
        if (RESIDENCY.forgetLoaded(modelId)) {
            YSMMesh mesh;
            try {
                mesh = takeFromEfMeshCache(accessor);
            } catch (Throwable t) {
                YSMEpicFightCompat.LOGGER.warn(
                        "YSM-EF Compat: Epic Fight mesh cache unreachable, releasing evicted model '{}' in place", modelId);
                try {
                    mesh = accessor.get();
                } catch (Throwable ignored) {
                    mesh = null;
                }
            }
            if (mesh != null) {
                // Delayed release (5 ticks, like the evicted textures): the
                // YSMMesh instance is shared by every entity using the model
                // and may still be drawn later in this frame (shadow/outline/
                // capture passes select meshes before the main pass draws
                // them). Destroying it immediately would use freed GL objects.
                // The next accessor.get() rebuilds a fresh instance meanwhile.
                MeshReleaseQueue.schedule(mesh);
            }
        }
        java.util.List<ResourceLocation> toRelease = TextureStore.releaseTexturesOfModel(modelId);
        YSMRuntimeModel.invalidate(modelId);
        YSMEpicFightCompat.LOGGER.debug("YSM-EF Compat: evicted model '{}' ({} textures released)", modelId, toRelease.size());
        return true;
    }

    /**
     * Remove the given accessor's loaded mesh instance from Epic Fight's private
     * static mesh cache (Meshes#MESHES, keyed by the accessor with no public
     * removal API) and return it, so the instance can be fully released. Returns
     * null when the cache has no entry for the accessor (the mesh was already
     * released by Epic Fight's own resource reload) and throws when the cache
     * cannot be reached reflectively - the caller then falls back to destroying
     * the mesh in place.
     */
    private static YSMMesh takeFromEfMeshCache(Meshes.MeshAccessor<?> accessor) {
        java.lang.reflect.Field field;
        try {
            field = Meshes.class.getDeclaredField("MESHES");
            field.setAccessible(true);
        } catch (Throwable t) {
            throw new IllegalStateException("Epic Fight mesh cache field unreachable", t);
        }
        Object map;
        try {
            map = field.get(null);
        } catch (Throwable t) {
            throw new IllegalStateException("Epic Fight mesh cache read failed", t);
        }
        if (!(map instanceof java.util.Map<?, ?>)) {
            throw new IllegalStateException("Epic Fight mesh cache is not a map");
        }
        Object removed = ((java.util.Map<Object, Object>) map).remove(accessor);
        return removed instanceof YSMMesh mesh ? mesh : null;
    }

    /**
     * Register the mesh accessor and texture state of one model from the
     * verified cache (manifest entry + texture cache files), without touching
     * the (encrypted) model packages. In-memory only: the texture bytes were
     * read (and the pack textures written) by the caller outside the class
     * lock, so the render thread never blocks on file I/O while the lock is
     * held by a worker.
     */
    private static boolean registerFromCache(String modelId, JsonObject modelEntry, Map<String, byte[]> textureBytes) {
        try {
            String meshId = modelEntry.get("mesh").getAsString();
            RESIDENCY.estimateBaseBytes(modelId, modelEntry.get("msize").getAsLong() * 4
                    + modelEntry.get("rsize").getAsLong() * 3);

            // Invalidate before scheduling compilation. Doing this when the
            // accessor is drained on the render thread can discard a preload
            // that has already finished and force a synchronous first draw.
            YSMRuntimeModel.invalidate(modelId);

            if (modelEntry.has("textures") && modelEntry.get("textures").isJsonObject()) {
                for (Map.Entry<String, JsonElement> texEntry : modelEntry.getAsJsonObject("textures").entrySet()) {
                    JsonObject tex = texEntry.getValue().getAsJsonObject();
                    ResourceLocation rl = ResourceLocation.parse(tex.get("rl").getAsString());
                    int format = tex.has("fmt") ? tex.get("fmt").getAsInt() : 0;
                    byte[] bytes = textureBytes.get(texEntry.getKey());
                    if (bytes != null) {
                        TextureStore.registerTexture(modelId, texEntry.getKey(), rl, bytes, format != 0
                                ? new int[]{tex.has("w") ? tex.get("w").getAsInt() : 0,
                                tex.has("h") ? tex.get("h").getAsInt() : 0, format} : null);
                    }
                }
            }
            // The accessor itself is created on the render thread (see
            // PendingMeshRegistration / drainPendingMeshRegistrations): EF's
            // MeshAccessor.create writes its non-thread-safe ACCESSORS map.
            // Enqueued last so a texture-registration failure cannot leave a
            // zombie registration behind (the caller re-converts then).
            MODELS.queued(modelId);
            PENDING_MESH_REGISTRATIONS.add(new PendingMeshRegistration(modelId, meshId, LOAD_GENERATION.get()));
            // restore path: compile the runtime scripts on the background pool so
            // the first draw does not compile them inline on the render thread
            preloadRuntimeAsync(modelId);
            return true;
        } catch (Exception e) {
            MODELS.removeAccessor(modelId);
            return false;
        }
    }

    /**
     * Submit the runtime script compilation of a model to the background pool
     * (used by the cache-restore path and by TLM model registration).
     */
    public static void preloadRuntimeAsync(String modelId) {
        YSMRuntimeModel.preloadAsync(modelId, LAZY_POOL);
    }

    /**
     * Merge one converted model into the registries and the manifest. Only the
     * caller under the YSMMeshLibrary lock (render thread or worker).
     */
    private static void registerModelResult(ModelResult result) {
        RESIDENCY.estimateBaseBytes(result.modelId(), result.meshSize() * 4 + result.runtimeSize() * 3);
        YSMRuntimeModel.invalidate(result.modelId());
        for (TextureEntry tex : result.textures()) {
            TextureStore.registerTexture(result.modelId(), tex.textureName(), tex.location(), tex.data(), tex.info());
        }

        // The accessor is created on the render thread (see
        // PendingMeshRegistration / drainPendingMeshRegistrations): EF's
        // MeshAccessor.create writes its non-thread-safe ACCESSORS map.
        MODELS.queued(result.modelId());
        PENDING_MESH_REGISTRATIONS.add(new PendingMeshRegistration(
                result.modelId(), result.meshId(), LOAD_GENERATION.get()));
        preloadRuntimeAsync(result.modelId());

        ManifestStore.update(result.modelId(), YsmModelManifestEntry.from(result));
        if (YSMEpicFightCompat.LOGGER.isDebugEnabled()) {
            YSMEpicFightCompat.LOGGER.debug("YSM-EF Compat: converted model '{}' -> {} quads", result.modelId(), result.quads());
        }
    }

    /**
     * Drop every registered mesh/accessor and cached texture state so the next
     * mesh lookup re-validates and re-registers from disk (cheap) or re-converts
     * lazily (when model files changed). Also forgets failed/pending conversions
     * and the compiled runtime models. Called on resource reload (F3+T) and after
     * a "/ysm model reload" command.
     */
    public static synchronized void invalidateAll() {
        YsmExtraAnimationLibrary.invalidateAll();
        LOAD_GENERATION.incrementAndGet();
        com.ysmef.compat.model.runtime.YsmMeshSecondaryMotion.clear();
        MeshReleaseQueue.releaseAll();
        // Queued accessor registrations of the previous generation are stale
        // (drainPendingMeshRegistrations checks the generation); drop them so
        // the queue cannot grow across repeated reloads.
        PENDING_MESH_REGISTRATIONS.clear();
        // Release every loaded mesh from Epic Fight's own mesh cache too (its
        // key is our accessor, which is dropped below): without this the mesh
        // instances and their compute buffers stay referenced until Epic
        // Fight's next resource reload - which never runs on "/ysm model
        // reload" - so each invalidation would leak one mesh per loaded model.
        // On F3+T this is idempotent with Epic Fight's own reload: whichever
        // runs first removes the entry, the other finds nothing to release.
        for (Meshes.MeshAccessor<YSMMesh> accessor : MODELS.accessors()) {
            YSMMesh mesh;
            try {
                mesh = takeFromEfMeshCache(accessor);
            } catch (Throwable ignored) {
                continue;
            }
            if (mesh != null) {
                try {
                    mesh.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        MODELS.clear();
        TextureStore.invalidateAll();
        MISSING_REPORTED.clear();
        // No registration survives the invalidation, so nothing left to prewarm.
        RESIDENCY.clear();
        YSMMesh.clearDiagnostics();
        disposeAllPaths();
        YSMRuntimeModel.invalidateAll();
        com.ysmef.compat.model.runtime.YsmBindArmature.invalidateAll();
        // Re-read the user's bone overrides too: an edited hidden-bones.txt should
        // take effect on the same reload that rebuilds the runtime models, without
        // a game restart.
        com.ysmef.compat.model.runtime.YsmBoneOverrides.invalidate();
        // The per-model physics overrides are read when a model's pieces are built, and
        // the pieces are rebuilt by this same reload: dropping the cache here is what
        // makes an edited physics_overrides/<model>.json take effect on that reload
        // instead of on the next launch.
        com.ysmef.compat.model.runtime.YsmPhysicsOverrides.invalidate();
    }

    /**
     * Find the generated mesh accessor for the given YSM model id, generating
     * (lazily, on the background pool) and registering the model on first use.
     *
     * @return the mesh accessor, or null if the model is unavailable or its
     *         conversion has not finished yet (Epic Fight biped fallback)
     */
    public static Meshes.MeshAccessor<YSMMesh> findMesh(String modelId) {
        ensureModel(modelId);
        Meshes.MeshAccessor<YSMMesh> accessor = MODELS.accessor(modelId);
        if (accessor != null) {
            RESIDENCY.touch(modelId);
        }
        return accessor;
    }

    /**
     * Record that the model's mesh was actually instantiated (owns GL resources:
     * Epic Fight compute buffers + the GPU skinning buffers). Used by the LRU
     * eviction to release those resources. Called after accessor.get() succeeds.
     */
    public static void markMeshLoaded(String modelId) {
        RESIDENCY.markLoaded(modelId);
    }

    /**
     * Resolve the texture resource location for the given model + texture name.
     * Falls back to the model's first texture when the name is unknown.
     */
    public static ResourceLocation findTexture(String modelId, String textureName) {
        ensureModel(modelId);
        return TextureStore.findTexture(modelId, textureName);
    }

    /**
     * Upload the texture bytes to the texture manager if not done yet (delegated
     * to {@link TextureStore}; decode on the background pool, GL upload drained
     * on the render thread with a time budget).
     */
    public static void ensureTextureUploaded(ResourceLocation rl) {
        TextureStore.ensureTextureUploaded(rl);
    }

    /**
     * Drain the completed texture uploads on the render thread with a small
     * per-frame time budget (ModernYSM UploadManager UPLOAD_TIME_LIMIT_MS).
     * The DynamicTexture takes ownership of the decoded image.
     */
    public static void processPendingTextureUploads() {
        TextureStore.processPendingTextureUploads();
    }

    /**
     * Release textures that were evicted a few ticks ago (delayed so a texture
     * still referenced by the current frame's draws is not dropped mid-frame).
     * Called from the client tick.
     */
    public static void processPendingTextureReleases() {
        TextureStore.processPendingTextureReleases();
    }

    /**
     * Release evicted meshes whose delay elapsed (same cadence as
     * {@link #processPendingTextureReleases}, called from the client tick).
     * Must run on the render thread: the GL deletions require it. The mesh was
     * already removed from Epic Fight's mesh cache by the eviction, so any
     * later draw uses a freshly rebuilt instance.
     */
    public static void processPendingMeshReleases() {
        MeshReleaseQueue.processTick();
    }

    /**
     * Instantiate recently registered meshes on the render thread with a small
     * per-tick time budget (called from the client tick). accessor.get() does
     * the JSON parse + SkinnedMesh construction + compute setup - spread over
     * ticks after registration instead of paying it all on the first draw.
     */
    public static void prewarmMeshes() {
        long deadline = System.nanoTime() + PREWARM_BUDGET_NANOS;
        while (System.nanoTime() < deadline) {
            String modelId = MODELS.pollPrewarm();
            if (modelId == null) break;
            Meshes.MeshAccessor<YSMMesh> accessor = MODELS.accessor(modelId);
            if (accessor == null || RESIDENCY.isLoaded(modelId)
                    || MODELS.pending(modelId) || MODELS.failed(modelId)) {
                continue;
            }
            try {
                accessor.get();
                RESIDENCY.markLoaded(modelId);
            } catch (Throwable t) {
                evictModel(modelId);
                MODELS.fail(modelId, LOAD_GENERATION.get());
                YSMEpicFightCompat.LOGGER.warn(
                        "YSM-EF Compat: failed to prewarm mesh for '{}'", modelId, t);
            }
        }
    }

    /**
     * Whether the texture was fully uploaded to the texture manager (its GL
     * texture id is valid). Textures still decoding/uploading asynchronously
     * must not be bound by the GPU path - their GL id is not ready yet and
     * binding it would draw the mesh untextured (white) for a frame or two;
     * the caller falls back to Epic Fight's render path in the meantime.
     */
    public static boolean isTextureUploaded(ResourceLocation rl) {
        return TextureStore.isTextureUploaded(rl);
    }

    /**
     * Whether the model texture has translucent pixels (any alpha below 253),
     * driving the GPU path's second (blended) draw pass. Unknown textures are
     * treated as opaque.
     */
    public static boolean isTranslucentTexture(ResourceLocation rl) {
        return TextureStore.isTranslucentTexture(rl);
    }
}
