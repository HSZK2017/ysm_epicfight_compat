package com.ysmef.compat.model;

import com.mojang.blaze3d.platform.NativeImage;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.config.YSMCompatConfig;
import com.ysmef.compat.util.ByteBudget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Texture pipeline of the generated-mesh cache, extracted from the former
 * YSMMeshLibrary: raw texture bytes, decoded NativeImages, GL uploads
 * (with a per-frame time budget), delayed releases, translucency flags and the
 * pack/cache file layout ("textures/&lt;model&gt;/...", the texturecache dir
 * and the generated resource pack root). CPU image decoding lives in
 * {@link TextureDecoder}; this class owns the handoff to the upload queue.
 *
 * Threading contract (unchanged from the original): byte registration and
 * image DECODING run on the background decode pool; GL uploads and releases
 * run on the render thread (processPendingTextureUploads is drained with a
 * time budget; evicted textures/meshes are released a few ticks later so the
 * current frame's draws never use freed resources mid-frame).
 */
public final class TextureStore {

    private static final Path CONFIG_ROOT = Paths.get("config", "ysm_epicfight_compat");
    /** Root of the generated resource pack (meshes, runtime JSONs, textures). */
    public static final Path PACK_ROOT = CONFIG_ROOT.resolve("resourcepack");
    private static final Path PACK_META = PACK_ROOT.resolve("pack.mcmeta");
    private static final Path TEXTURE_CACHE_DIR = CONFIG_ROOT.resolve("texturecache");

    private static final String MESH_NAMESPACE = YSMEpicFightCompat.MODID;

    /** textureRL -> original encoded texture bytes (registered into the texture manager on demand). */
    private static final Map<ResourceLocation, byte[]> TEXTURE_DATA = new ConcurrentHashMap<>();

    /** textureRL -> [width, height, format] (format: -1=raw RGBA, 1=BMP, 2=PNG, 3=JPEG, 4=WEBP, 5=AVIF). */
    private static final Map<ResourceLocation, int[]> TEXTURE_INFO = new ConcurrentHashMap<>();

    /**
     * modelId -> (textureName -> textureRL). The second-level LinkedHashMap keeps
     * registration order, which findTexture's fallback ("the model's first
     * texture") relies on.
     *
     * <p>F10: ResourceLocation keys and this per-model index remove the per-frame
     * {@code modelId + "#" + textureName} concatenation and the whole-table
     * {@code startsWith} scan that a texture-name miss used to trigger. Every
     * access holds this map's monitor - the render thread reads while worker
     * threads register new models.
     */
    private static final Map<String, LinkedHashMap<String, ResourceLocation>> TEXTURE_LOCATIONS = new LinkedHashMap<>();

    private static final Map<String, TextureAliases> ALIASES = new LinkedHashMap<>();
    private static final Map<String, ResourceLocation> DEFAULT_TEXTURES = new LinkedHashMap<>();

    /** textureRL -> the token successfully registered in the texture manager. */
    private static final Map<ResourceLocation, Long> UPLOADED_TEXTURES = new ConcurrentHashMap<>();

    /**
     * ModernYSM-style texture pipeline (see UploadManager): image decoding runs
     * on the background pool, and the GL uploads are drained on the render
     * thread with a small per-frame time budget, so large textures no longer
     * hitch the first draw. Texture releases are delayed a few ticks so a
     * texture still referenced by the current frame is never dropped mid-frame.
     *
     * <p>F10: every texture-keyed table below uses the ResourceLocation itself -
     * cheap equals/hashCode, no allocation - instead of the {@code toString()}
     * keys the render thread used to build per draw. The values encode texture
     * identity/state; none of them is derived from the string form.
     */
    /** A new token is assigned whenever a texture's bytes are replaced. */
    private static final AtomicLong NEXT_TEXTURE_TOKEN = new AtomicLong();
    private static final Map<ResourceLocation, Long> TEXTURE_TOKENS = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, Long> PENDING_TEXTURE_DECODES = new ConcurrentHashMap<>();
    private static final java.util.Queue<TextureUploadTask> COMPLETED_UPLOADS = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final Map<ResourceLocation, Integer> PENDING_RELEASES = new ConcurrentHashMap<>();
    private static final int RELEASE_DELAY_TICKS = 5;
    private static final long TEXTURE_UPLOAD_BUDGET_NANOS = 10_000_000L;

    /** textureRL -> true when the texture has translucent pixels (alpha < 253). */
    private static final Map<ResourceLocation, Boolean> TEXTURE_TRANSLUCENT = new ConcurrentHashMap<>();

    private static final ByteBudget DECODED_BYTES = new ByteBudget();
    private static final Map<ResourceLocation, Long> FAILED_TEXTURES = new ConcurrentHashMap<>();
    private record TextureCost(long token, long bytes) {}
    private static final Map<ResourceLocation, TextureCost> DECODED_COSTS = new ConcurrentHashMap<>();

    private record TextureUploadTask(ResourceLocation location, NativeImage image,
                                     boolean translucent, long token, ByteBudget.Lease lease) {
        void close() {
            try { image.close(); } finally { lease.close(); }
        }
    }

    /** Background decode pool (image decoding is pure CPU work). */
    private static final ExecutorService DECODE_POOL = new java.util.concurrent.ThreadPoolExecutor(
            2, 4, 30L, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(32), runnable -> {
                Thread thread = new Thread(runnable, "ysm-ef-texture");
                thread.setDaemon(true);
                return thread;
            }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    private TextureStore() {}

    // ------------------------------------------------------------------
    // Public queries
    // ------------------------------------------------------------------

    /** The resource pack root that should be registered as a client resource pack. */
    public static Path getPackRoot() {
        return PACK_ROOT;
    }

    /**
     * Whether the texture was fully uploaded to the texture manager (its GL
     * texture id is valid). Textures still decoding/uploading asynchronously
     * must not be bound by the GPU path - their GL id is not ready yet and
     * binding it would draw the mesh untextured (white) for a frame or two;
     * the caller falls back to Epic Fight's render path in the meantime.
     */
    public static boolean isTextureUploaded(ResourceLocation rl) {
        Long uploaded = rl == null ? null : UPLOADED_TEXTURES.get(rl);
        return uploaded != null && uploaded.equals(TEXTURE_TOKENS.get(rl));
    }

    private static final ResourceLocation WAITING_TEXTURE = ResourceLocation.withDefaultNamespace("missingno");

    /** Do not let EF's texture fallback synchronously decode a pending or rejected generated image. */
    public static ResourceLocation drawableTexture(ResourceLocation location) {
        if (location != null && (TEXTURE_DATA.containsKey(location) || PENDING_RELEASES.containsKey(location))
                && !isTextureUploaded(location)) return WAITING_TEXTURE;
        return location;
    }

    /**
     * Whether the model texture has translucent pixels (any alpha below 253),
     * driving the GPU path's second (blended) draw pass. Unknown textures are
     * treated as opaque.
     */
    public static boolean isTranslucentTexture(ResourceLocation rl) {
        if (rl == null) {
            return false;
        }
        return Boolean.TRUE.equals(TEXTURE_TRANSLUCENT.get(rl));
    }

    /** Exact name, unique alias, declared default, then first in YSM registration order. */
    public static ResourceLocation findTexture(String modelId, String textureName) {
        synchronized (TEXTURE_LOCATIONS) {
            var textures = TEXTURE_LOCATIONS.get(modelId);
            if (textures == null || textures.isEmpty()) return null;
            if (textureName != null && !textureName.isBlank()) {
                ResourceLocation exact = textures.get(textureName);
                if (exact != null) return exact;
                TextureAliases aliases = ALIASES.computeIfAbsent(modelId, id -> new TextureAliases(textures));
                String key = aliases.resolve(textures, textureName);
                if (key != null) return textures.get(key);
            }
            ResourceLocation fallback = DEFAULT_TEXTURES.get(modelId);
            return fallback != null ? fallback : textures.values().iterator().next();
        }
    }

    /** Precompute aliases on the first miss. A null entry denotes an ambiguous alias. */
    private static final class TextureAliases {
        private final Map<String, String> aliases = new java.util.HashMap<>();

        TextureAliases(Map<String, ?> textures) {
            for (String name : textures.keySet()) {
                if (name == null) continue;
                String path = name.replace('\\', '/');
                String file = path.substring(path.lastIndexOf('/') + 1);
                add(path, name);
                add(withoutExtension(path), name);
                add(file, name);
                add(withoutExtension(file), name);
            }
        }

        private void add(String alias, String name) {
            if (!aliases.containsKey(alias)) aliases.put(alias, name);
            else if (!name.equals(aliases.get(alias))) aliases.put(alias, null);
        }

        String resolve(Map<String, ?> textures, String name) {
            if (name == null || name.isBlank()) return null;
            if (textures.containsKey(name)) return name;
            String path = name.replace('\\', '/');
            if (textures.containsKey(path)) return path;
            if (aliases.containsKey(path)) return aliases.get(path);
            String stem = withoutExtension(path);
            if (aliases.containsKey(stem)) return aliases.get(stem);
            String file = path.substring(path.lastIndexOf('/') + 1);
            if (aliases.containsKey(file)) return aliases.get(file);
            return aliases.get(withoutExtension(file));
        }
    }

    private static String withoutExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > name.lastIndexOf('/') + 1 && isImageExtension(name.substring(dot + 1))
                ? name.substring(0, dot) : name;
    }

    private static boolean isImageExtension(String extension) {
        return switch (extension.toLowerCase(java.util.Locale.ROOT)) {
            case "png", "jpg", "jpeg", "bmp", "webp", "avif" -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------
    // Registration
    // ------------------------------------------------------------------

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
        ResourceLocation rl = ResourceLocation.fromNamespaceAndPath(MESH_NAMESPACE,
                "textures/" + relativePath + ".png");
        registerBytes(rl, data, null, true);
        return rl;
    }

    private static void registerBytes(ResourceLocation rl, byte[] data, int[] info, boolean decoded) {
        // Revoke the previous generation before changing its bytes or raw dimensions.
        TEXTURE_TOKENS.remove(rl);
        TEXTURE_DATA.put(rl, data);
        if (info == null) TEXTURE_INFO.remove(rl);
        else TEXTURE_INFO.put(rl, info.clone());
        PENDING_TEXTURE_DECODES.remove(rl);
        UPLOADED_TEXTURES.remove(rl);
        DECODED_COSTS.remove(rl);
        FAILED_TEXTURES.remove(rl);
        TEXTURE_TRANSLUCENT.remove(rl);
        closeStaleUploads(rl);
        long token = NEXT_TEXTURE_TOKEN.incrementAndGet();
        if (!decoded) FAILED_TEXTURES.put(rl, token);
        TEXTURE_TOKENS.put(rl, token);
    }

    private static boolean isCurrentTexture(ResourceLocation rl, long token) {
        return Long.valueOf(token).equals(TEXTURE_TOKENS.get(rl));
    }

    /** Register one converted model's texture entry (locations/data/info tables). */
    public static void registerTexture(String modelId, String textureName, ResourceLocation location,
                                       byte[] data, int[] info) {
        registerTexture(modelId, textureName, location, data, info, true, false);
    }

    public static void registerTexture(String modelId, String textureName, ResourceLocation location,
                                       byte[] data, int[] info, boolean decoded, boolean isDefault) {
        synchronized (TEXTURE_LOCATIONS) {
            LinkedHashMap<String, ResourceLocation> textures = TEXTURE_LOCATIONS.get(modelId);
            if (textures == null) {
                textures = new LinkedHashMap<>();
                TEXTURE_LOCATIONS.put(modelId, textures);
            }
            registerBytes(location, data, info, decoded);
            ALIASES.remove(modelId);
            ResourceLocation previous = textures.put(textureName, location);
            if (isDefault || (previous != null && previous.equals(DEFAULT_TEXTURES.get(modelId)))) {
                DEFAULT_TEXTURES.put(modelId, location);
            }
        }
    }

    /**
     * Release every texture entry of one model (eviction): drop the registrations
     * and schedule the GL release a few ticks later (the texture may still be
     * referenced by the current frame's draws).
     *
     * @return the released resource locations (for logging)
     */
    public static List<ResourceLocation> releaseTexturesOfModel(String modelId) {
        LinkedHashMap<String, ResourceLocation> textures;
        synchronized (TEXTURE_LOCATIONS) {
            textures = TEXTURE_LOCATIONS.remove(modelId);
            DEFAULT_TEXTURES.remove(modelId);
            ALIASES.remove(modelId);
        }
        if (textures == null) {
            return java.util.Collections.emptyList();
        }
        // Snapshot the values before touching the other tables; insertion order
        // matches the old global-map iteration order for this model.
        List<ResourceLocation> toRelease = new java.util.ArrayList<>(textures.values());
        for (ResourceLocation rl : toRelease) {
            TEXTURE_DATA.remove(rl);
            DECODED_COSTS.remove(rl);
            FAILED_TEXTURES.remove(rl);
            TEXTURE_TOKENS.remove(rl);
            PENDING_TEXTURE_DECODES.remove(rl);
            TEXTURE_INFO.remove(rl);
            UPLOADED_TEXTURES.remove(rl);
            TEXTURE_TRANSLUCENT.remove(rl);
            // delayed release: the texture may still be referenced by the current
            // frame's draws; release it a few ticks later (see processPendingTextureReleases)
            PENDING_RELEASES.put(rl, RELEASE_DELAY_TICKS);
            closeStaleUploads(rl);
        }
        return toRelease;
    }

    /**
     * Import a complete texture registration snapshot (tool/test entrypoint).
     *
     * <p>The {@code locations} keys keep the legacy {@code modelId + "#" +
     * textureName} form for importing existing snapshots; they are parsed once into the per-model
     * index. The {@code data}/{@code info} keys are the texture resource
     * locations in string form and are converted to ResourceLocation keys - the
     * one place a parse is acceptable, because this runs once per bulk import, never per frame. Callers must not put '#' in a model id.
     */
    public static void replaceAll(Map<String, ResourceLocation> locations,
                                  Map<String, byte[]> data, Map<String, int[]> info) {
        Map<String, LinkedHashMap<String, ResourceLocation>> rebuilt = new LinkedHashMap<>();
        for (Map.Entry<String, ResourceLocation> entry : locations.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            int separator = key.indexOf('#');
            if (separator < 0) {
                continue;
            }
            String modelId = key.substring(0, separator);
            String textureName = key.substring(separator + 1);
            LinkedHashMap<String, ResourceLocation> textures = rebuilt.get(modelId);
            if (textures == null) {
                textures = new LinkedHashMap<>();
                rebuilt.put(modelId, textures);
            }
            textures.put(textureName, entry.getValue());
        }
        synchronized (TEXTURE_LOCATIONS) {
            TEXTURE_LOCATIONS.clear();
            DEFAULT_TEXTURES.clear();
            ALIASES.clear();
            TEXTURE_LOCATIONS.putAll(rebuilt);
        }
        TEXTURE_DATA.clear();
        DECODED_COSTS.clear();
        FAILED_TEXTURES.clear();
        TEXTURE_TOKENS.clear();
        PENDING_TEXTURE_DECODES.clear();
        closeQueuedUploads();
        for (Map.Entry<String, byte[]> entry : data.entrySet()) {
            // tryParse, not parse: a malformed key would make this one-time
            // full-library replacement throw. Keys are built from
            // ResourceLocation#toString in the conversion pipeline, so the null
            // branch is defensive only (the old String-keyed map simply never
            // matched such a key at lookup time, which skipping reproduces).
            ResourceLocation rl = ResourceLocation.tryParse(entry.getKey());
            if (rl == null) {
                continue;
            }
            TEXTURE_DATA.put(rl, entry.getValue());
            TEXTURE_TOKENS.put(rl, NEXT_TEXTURE_TOKEN.incrementAndGet());
        }
        TEXTURE_INFO.clear();
        for (Map.Entry<String, int[]> entry : info.entrySet()) {
            ResourceLocation rl = ResourceLocation.tryParse(entry.getKey());
            if (rl != null) {
                TEXTURE_INFO.put(rl, entry.getValue());
            }
        }
        UPLOADED_TEXTURES.clear();
        TEXTURE_TRANSLUCENT.clear();
    }

    /** Drop every texture registration and pending release (resource reload). */
    public static void invalidateAll() {
        java.util.Set<ResourceLocation> textureKeys = new java.util.HashSet<>(UPLOADED_TEXTURES.keySet());
        textureKeys.addAll(PENDING_RELEASES.keySet());
        TEXTURE_TOKENS.clear();
        TEXTURE_DATA.clear();
        DECODED_COSTS.clear();
        FAILED_TEXTURES.clear();
        TEXTURE_INFO.clear();
        synchronized (TEXTURE_LOCATIONS) {
            TEXTURE_LOCATIONS.clear();
            DEFAULT_TEXTURES.clear();
            ALIASES.clear();
        }
        UPLOADED_TEXTURES.clear();
        TEXTURE_TRANSLUCENT.clear();
        PENDING_TEXTURE_DECODES.clear();
        closeQueuedUploads();
        PENDING_RELEASES.clear();
        for (ResourceLocation textureKey : textureKeys) {
            try {
                Minecraft.getInstance().getTextureManager().release(textureKey);
            } catch (Throwable t) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to release texture {} on reload", textureKey, t);
            }
        }
    }

    private static void closeQueuedUploads() {
        TextureUploadTask task;
        while ((task = COMPLETED_UPLOADS.poll()) != null) {
            try {
                task.close();
            } catch (Throwable t) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to close decoded texture {}", task.location(), t);
            }
        }
    }

    // ------------------------------------------------------------------
    // Upload pipeline
    // ------------------------------------------------------------------

    /**
     * Upload the texture bytes to the texture manager if not done yet. The image
     * decode runs on the background pool; the GL upload is drained on the render
     * thread (see {@link #processPendingTextureUploads()}), so the first draw of
     * a model no longer blocks on large PNG decodes (the texture may briefly
     * render as missing for a frame or two, like ModernYSM's async uploads).
     */
    public static void ensureTextureUploaded(ResourceLocation rl) {
        if (rl == null || isTextureUploaded(rl)) {
            return;
        }
        byte[] data = TEXTURE_DATA.get(rl);
        if (data == null) {
            return;
        }
        Long token = TEXTURE_TOKENS.get(rl);
        if (token == null || token.equals(FAILED_TEXTURES.get(rl)) || TEXTURE_DATA.get(rl) != data
                || PENDING_TEXTURE_DECODES.putIfAbsent(rl, token) != null) {
            return;
        }
        // a re-upload cancels any delayed release of the same resource location
        PENDING_RELEASES.remove(rl);
        try {
            // Queued work owns identity only; eviction must not leave old encoded arrays pinned in closures.
            DECODE_POOL.execute(() -> decodeForUpload(rl, token));
        } catch (java.util.concurrent.RejectedExecutionException full) {
            PENDING_TEXTURE_DECODES.remove(rl, token); // next visible draw may retry
        }
    }

    private static void decodeForUpload(ResourceLocation rl, long token) {
        NativeImage image = null;
        ByteBudget.Lease lease = null;
        boolean queued = false;
        byte[] data = TEXTURE_DATA.get(rl);
        int[] info = TEXTURE_INFO.get(rl);
        try {
            if (data == null || !isCurrentTexture(rl, token)) return;
            long rgbaBytes = TextureDimensions.decodedBytes(data, info);
            long limit = pipelineLimitBytes();
            long cost = decodeCost(data, info, rgbaBytes, limit);
            lease = DECODED_BYTES.tryReserve(cost, limit, 128);
            if (lease == null || !isCurrentTexture(rl, token)) return;
            image = TextureDecoder.decodeTexture(rl, data, info);
            long actual = TextureDimensions.rgbaBytes(image.getWidth(), image.getHeight());
            if (actual > rgbaBytes) throw new IOException("Decoded texture exceeds its declared dimensions");
            if (!isCurrentTexture(rl, token)) return;
            boolean translucent = TextureDecoder.hasTranslucentPixels(image);
            if (isCurrentTexture(rl, token)) {
                TextureUploadTask task = new TextureUploadTask(rl, image, translucent, token, lease);
                TextureCost memory = new TextureCost(token, actual);
                DECODED_COSTS.put(rl, memory);
                COMPLETED_UPLOADS.add(task);
                queued = true;
                image = null;
                lease = null; // the queued task now owns both
                if (!isCurrentTexture(rl, token)) {
                    DECODED_COSTS.remove(rl, memory);
                    if (COMPLETED_UPLOADS.remove(task)) task.close();
                }
            }
        } catch (Exception | LinkageError e) {
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to decode texture {} (format={}, bytes={}, token={})",
                    rl, TextureDimensions.format(data, info), data.length, token, e);
            markDecodeFailed(rl, token);
        } finally {
            try { if (image != null) image.close(); }
            finally { if (lease != null) lease.close(); }
            if (!queued) PENDING_TEXTURE_DECODES.remove(rl, token);
        }
    }

    private static void markDecodeFailed(ResourceLocation location, long token) {
        if (!isCurrentTexture(location, token)) return;
        FAILED_TEXTURES.put(location, token);
        if (!isCurrentTexture(location, token)) FAILED_TEXTURES.remove(location, token);
    }

    private static long decodeCost(byte[] data, int[] info, long rgbaBytes, long limit) throws IOException {
        int copies = switch (TextureDimensions.format(data, info)) {
            case AVIF -> 5; // high bit depth planes, converted ARGB and native pixels
            case BMP, WEBP -> 3;
            default -> 1;
        };
        if (rgbaBytes > (limit - data.length) / copies) {
            throw new IOException("Texture exceeds the decoded-image budget of " + limit + " bytes");
        }
        return data.length + rgbaBytes * copies;
    }

    private static long pipelineLimitBytes() {
        try { return YSMCompatConfig.TEXTURE_PIPELINE_MIB.get() * 1024L * 1024L; }
        catch (IllegalStateException notLoaded) { return 256L * 1024 * 1024; }
    }

    private static void closeStaleUploads(ResourceLocation location) {
        for (TextureUploadTask task : COMPLETED_UPLOADS) {
            if (task.location().equals(location) && !isCurrentTexture(location, task.token())
                    && COMPLETED_UPLOADS.remove(task)) task.close();
        }
    }

    /** Encoded bytes plus decoded/GL storage estimates; no decoding, I/O or GL queries. */
    public static long estimatedModelBytes(String modelId) {
        long bytes = 0;
        synchronized (TEXTURE_LOCATIONS) {
            Map<String, ResourceLocation> textures = TEXTURE_LOCATIONS.get(modelId);
            if (textures == null) return 0;
            for (ResourceLocation location : textures.values()) {
                byte[] encoded = TEXTURE_DATA.get(location);
                bytes += encoded == null ? 0 : encoded.length;
                TextureCost decoded = DECODED_COSTS.get(location);
                if (decoded != null && isCurrentTexture(location, decoded.token())) bytes += decoded.bytes();
            }
        }
        return bytes;
    }

    /**
     * Drain the completed texture uploads on the render thread with a small
     * per-frame time budget (ModernYSM UploadManager UPLOAD_TIME_LIMIT_MS).
     * Called only at render-tick START. The DynamicTexture takes ownership of
     * the decoded image; leftovers wait for the next render tick.
     */
    public static void processPendingTextureUploads() {
        FrameTaskDrain.drain(COMPLETED_UPLOADS, TextureStore::uploadTexture,
                System::nanoTime, TEXTURE_UPLOAD_BUDGET_NANOS);
    }

    private static void uploadTexture(TextureUploadTask task) {
        try {
            ResourceLocation location = task.location();
            if (!isCurrentTexture(location, task.token())) {
                task.image().close();
                return;
            }
            PENDING_RELEASES.remove(location);
            DynamicTexture texture;
            try {
                texture = new DynamicTexture(task.image());
            } catch (Throwable t) {
                task.image().close();
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to create texture {}", location, t);
                return;
            }
            try {
                Minecraft.getInstance().getTextureManager().register(location, texture);
            } catch (Throwable t) {
                texture.close();
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to upload texture {}", location, t);
                return;
            }
            TEXTURE_TRANSLUCENT.put(location, task.translucent());
            UPLOADED_TEXTURES.put(location, task.token());
        } finally {
            task.lease().close();
            PENDING_TEXTURE_DECODES.remove(task.location(), task.token());
        }
    }

    /**
     * Release textures that were evicted a few ticks ago (delayed so a texture
     * still referenced by the current frame's draws is not dropped mid-frame).
     * Called from the client tick.
     */
    public static void processPendingTextureReleases() {
        if (PENDING_RELEASES.isEmpty()) {
            return;
        }
        for (java.util.Iterator<Map.Entry<ResourceLocation, Integer>> it = PENDING_RELEASES.entrySet().iterator();
             it.hasNext(); ) {
            Map.Entry<ResourceLocation, Integer> entry = it.next();
            int left = entry.getValue() - 1;
            if (left <= 0) {
                it.remove();
                try {
                    Minecraft.getInstance().getTextureManager().release(entry.getKey());
                } catch (Throwable ignored) {
                }
            } else {
                entry.setValue(left);
            }
        }
    }

    // ------------------------------------------------------------------
    // Pack/cache file layout
    // ------------------------------------------------------------------

    /**
     * The shared path prefix of every generated texture of a model
     * ("textures/<model>/"). RealCamera bind targets use it as the textureId
     * matcher: it matches all texture variants of the model (the UV layout is
     * per-model, the captured texture id is "...:textures/<model>/<tex>.png").
     */
    public static String textureIdPrefixOf(String modelId) {
        return "textures/" + sanitize(modelId) + "/";
    }

    /** Ensure the pack/cache skeleton exists (pack.mcmeta + cache dir). */
    public static void preparePackFolder() {
        try {
            Files.createDirectories(PACK_ROOT);
            Files.createDirectories(TEXTURE_CACHE_DIR);
            if (!Files.exists(PACK_META)) {
                Files.writeString(PACK_META, """
                        {
                            "pack": {
                                "description": "YSM-EF Compat generated meshes",
                                "pack_format": 15
                            }
                        }
                        """, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            YSMEpicFightCompat.LOGGER.error("YSM-EF Compat: failed to prepare generated pack folder", e);
        }
    }

    private static ResourceLocation textureLocation(String modelId, String textureName) {
        return ResourceLocation.fromNamespaceAndPath(MESH_NAMESPACE,
                "textures/" + sanitize(modelId) + "/" + textureKey(textureName) + ".png");
    }

    // ResourceLocation must be lowercase. Reserve one namespace for case-sensitive or
    // otherwise lossy keys so a literal filename cannot shadow an encoded one.
    private static String textureKey(String name) {
        String safe = sanitize(name);
        if (safe.equals(name) && !safe.startsWith("_key/")) return safe;
        try {
            byte[] bytes = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return "_key/" + java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Path textureCachePath(ResourceLocation rl) {
        return textureCachePath(TEXTURE_CACHE_DIR, rl);
    }

    private static Path textureCachePath(Path cacheRoot, ResourceLocation rl) {
        return guardedResolve(cacheRoot, cacheRoot.resolve(rl.getNamespace()).resolve(rl.getPath()));
    }

    /**
     * Write the texture into the generated resource pack folder
     * (assets/&lt;ns&gt;/&lt;path&gt;), so the texture resolves through the
     * ResourceManager. The DynamicTexture registration alone is not enough:
     * Epic Fight's compute-shader path (and GeckoLib's AnimatableTexture
     * wrapper) bind textures by resource location and fail with a
     * FileNotFoundException when only a DynamicTexture exists, rendering the
     * converted mesh with a garbage/missing texture (red edges).
     *
     * Preserve PNG payloads. Convert other formats to real PNG bytes, including
     * JPEG, for consumers that check the extension or require a PNG signature.
     */
    public static boolean stagePackTexture(GeneratedPack.StagedFiles staged, ResourceLocation rl,
                                        byte[] data, int[] info, boolean forceRewrite) throws IOException {
        Path file = guardedResolve(PACK_ROOT, PACK_ROOT.resolve("assets").resolve(rl.getNamespace()).resolve(rl.getPath()));
        if (file == null) {
            throw new IOException("Pack texture path escapes the pack root: " + rl);
        }
        var format = TextureDimensions.format(data, info);
        NativeImage decoded;
        try {
            decodeCost(data, info, TextureDimensions.decodedBytes(data, info), pipelineLimitBytes());
            decoded = TextureDecoder.decodeTexture(rl, data, info);
        } catch (IOException | RuntimeException | LinkageError e) {
            // Preserve the source bytes for verification and retry on reload. Never publish the
            // last generation's PNG under the new generation's name.
            staged.removeOnPublish(file);
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to decode pack texture {} (format={}, bytes={})",
                    rl, format, data.length, e);
            return false;
        }
        try (NativeImage image = decoded) {
            if (format == TextureDimensions.Format.PNG) {
                if (forceRewrite || !Files.isRegularFile(file) || Files.size(file) != data.length
                        || !java.util.Arrays.equals(Files.readAllBytes(file), data)) {
                    Files.write(staged.stage(file), data);
                }
            } else {
                image.writeToFile(staged.stage(file));
            }
        }
        return true;
    }

    /** Prepare both the encoded cache and the resource-pack copy of a converted texture. */
    public static boolean stageTexture(GeneratedPack.StagedFiles staged, ResourceLocation rl,
                                    byte[] data, int[] info) throws IOException {
        Path cacheFile = textureCachePath(rl);
        if (cacheFile == null) {
            throw new IOException("Texture cache path escapes the cache root: " + rl);
        }
        Files.write(staged.stage(cacheFile), data);
        return stagePackTexture(staged, rl, data, info, true);
    }

    /** The resource location of a model's texture (conversion path). */
    public static ResourceLocation locationOf(String modelId, String textureName) {
        return textureLocation(modelId, textureName);
    }

    /**
     * The resource location of the model's default texture (mirrors the
     * fallback order used at render time).
     */
    public static String defaultTextureOf(String modelId, com.ysmef.compat.ysm.YsmModelPackage pkg) {
        if (pkg.textures.isEmpty()) return ResourceLocation.withDefaultNamespace("textures/entity/steve.png").toString();
        String key = new TextureAliases(pkg.textures).resolve(pkg.textures, pkg.defaultTexture);
        return locationOf(modelId, key != null ? key : pkg.textures.keySet().iterator().next()).toString();
    }

    /** Read one cached texture's bytes (cache-restore path), or null when absent/invalid. */
    public static byte[] readTextureCache(ResourceLocation rl) {
        Path cacheFile = textureCachePath(rl);
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return null;
        }
        try {
            return Files.readAllBytes(cacheFile);
        } catch (IOException e) {
            return null;
        }
    }

    /** Verify one cached texture's bytes against the manifest hash/size. */
    public static boolean verifyTextureCache(ResourceLocation rl, long size, String hash) {
        return verifyTextureCache(TEXTURE_CACHE_DIR, rl, size, hash);
    }

    /** {@link #verifyTextureCache(ResourceLocation, long, String)} against an explicit cache root. */
    public static boolean verifyTextureCache(Path cacheRoot, ResourceLocation rl, long size, String hash) {
        Path cacheFile = textureCachePath(cacheRoot, rl);
        if (cacheFile == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(cacheFile) || Files.size(cacheFile) != size) {
                return false;
            }
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(Files.readAllBytes(cacheFile))).equals(hash);
        } catch (Exception e) {
            // "The cache file could not be hashed" answers the same as "the hash differs" - the
            // texture is re-decoded, which is the right recovery - but an unreadable cache directory
            // then looks exactly like a normal cache miss on every texture, forever.
            YSMEpicFightCompat.LOGGER.debug(
                    "YSM-EF Compat: could not verify a cached texture, re-processing it: {}", e.toString());
            return false;
        }
    }

    /** Kept as the public format probe for existing callers. */
    public static boolean isRiffWebp(byte[] data) {
        return TextureDecoder.isRiffWebp(data);
    }

    /** Kept as the public format probe for existing callers. */
    public static boolean isFtypAvif(byte[] data) {
        return TextureDecoder.isFtypAvif(data);
    }

    // ------------------------------------------------------------------
    // Path safety
    // ------------------------------------------------------------------

    /**
     * Path-traversal defense: model ids are relative paths ("group/model") and
     * texture names may contain dots, so '.' and '/' are kept - but any ".." or
     * lone "." segment is rewritten to '_'. ResourceLocation validation does
     * NOT block ".." and Files.resolve resolves it for real, so without this an
     * untrusted .ysm model package could write/read anywhere under the game
     * directory through the generated pack / cache paths.
     */
    public static String sanitize(String value) {
        StringBuilder sb = new StringBuilder();
        boolean stripped = false;
        for (char c : value.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '/' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
                stripped = true;
            }
        }
        if (stripped) {
            sb.append('_').append(Integer.toHexString(value.hashCode()));
        }
        // Collapse empty segments (leading/doubled slashes, i.e. no
        // absolute-path form) and neutralize traversal segments.
        String[] segments = sb.toString().split("/");
        sb.setLength(0);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            if (segment.equals("..") || segment.equals(".")) {
                sb.append('_');
            } else {
                sb.append(segment);
            }
            sb.append('/');
        }
        if (sb.length() > 0) {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    /**
     * Return {@code candidate} normalized only when it stays inside
     * {@code root}; null otherwise. Defense in depth for the file sites fed by
     * resource locations (sanitize() already blocks traversal segments; this
     * catches any future caller that forgets).
     */
    private static Path guardedResolve(Path root, Path candidate) {
        Path normalized = candidate.normalize();
        return normalized.startsWith(root.normalize()) ? normalized : null;
    }
}
