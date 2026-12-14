package com.ysmef.compat.model.library;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.model.GeneratedPack;
import com.ysmef.compat.model.TextureStore;
import com.ysmef.compat.ysm.YsmModelPackage;
import net.minecraft.resources.ResourceLocation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Converts one YSM package into generated resources and a model-local result. */
final class YsmModelConverter {
    private final Path meshDir;
    private final Path runtimeDir;

    YsmModelConverter(Path meshDir, Path runtimeDir) {
        this.meshDir = meshDir;
        this.runtimeDir = runtimeDir;
    }

    /** Per-model conversion result produced by worker threads. */
    record TextureEntry(String textureName, ResourceLocation location, byte[] data, int[] info,
                        String hash, long size, boolean decoded) {
        void register(String modelId, String defaultTextureRL) {
            TextureStore.registerTexture(modelId, textureName, location, data, info, decoded,
                    location.toString().equals(defaultTextureRL));
        }
    }

    record ModelResult(String modelId, String meshId, int quads, long fingerprint,
                       long contentFingerprint, String defaultTextureRL,
                       String meshHash, long meshSize, String runtimeHash, long runtimeSize,
                       List<TextureEntry> textures, String skinSignature) {}

    /**
     * Worker: convert one model package (decrypt, write mesh + runtime JSON,
     * cache texture bytes). Pure CPU/disk work on model-local data; shared
     * registries are only touched by the caller thread when merging results.
     */
    ModelResult convertModel(String modelId, GeneratedPack.StagedFiles staged) {
        return convertModel(YsmModelPackage.load(modelId), staged);
    }

    ModelResult convertModel(YsmModelPackage pkg, GeneratedPack.StagedFiles staged) {
        if (pkg == null) {
            return null;
        }
        String modelId = pkg.modelId;
        try {
            if (pkg.geometry == null) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: skipping model '{}' (failed to load geometry)", modelId);
                return null;
            }

            List<TextureEntry> textures = new ArrayList<>();
            for (Map.Entry<String, byte[]> entry : pkg.textures.entrySet()) {
                ResourceLocation rl = TextureStore.locationOf(modelId, entry.getKey());
                int[] info = pkg.textureInfo.get(entry.getKey());
                byte[] data = entry.getValue();
                boolean decoded = TextureStore.stageTexture(staged, rl, data, info);
                textures.add(new TextureEntry(entry.getKey(), rl, data, info, GeneratedModelCache.sha256Hex(data), data.length, decoded));
            }
            String defaultTextureRL = TextureStore.defaultTextureOf(modelId, pkg);

            String meshId = TextureStore.sanitize(modelId);
            Path outFile = staged.stage(meshDir.resolve(meshId + ".json"));
            Path runtimeFile = staged.stage(runtimeDir.resolve(meshId + ".json"));
            LocalSkinProfile profile = LocalSkinProfile.read(modelId);
            int quads = EFMeshJsonWriter.write(pkg, outFile, runtimeFile, defaultTextureRL, profile);
            if (quads < 0) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: skipping model '{}' (no geometry after conversion)", modelId);
                return null;
            }
            String meshHash = GeneratedModelCache.sha256Hex(outFile);
            long meshSize = Files.size(outFile);
            String runtimeHash = GeneratedModelCache.sha256Hex(runtimeFile);
            long runtimeSize = Files.size(runtimeFile);

            return new ModelResult(modelId, meshId, quads, YsmModelPackage.fingerprint(modelId),
                    // Precomputed during the package load (the same FNV-1a over
                    // the decrypted payload) - avoid decrypting the whole package
                    // a second time just for the manifest.
                    pkg.contentFingerprint != -1L ? pkg.contentFingerprint : YsmModelPackage.contentFingerprint(modelId),
                    defaultTextureRL,
                    meshHash, meshSize, runtimeHash, runtimeSize, textures, profile.signature());
        } catch (Exception e) {
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to convert model {}", modelId, e);
            return null;
        }
    }
}
