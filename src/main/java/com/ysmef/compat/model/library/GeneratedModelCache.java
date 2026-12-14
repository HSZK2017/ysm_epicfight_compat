package com.ysmef.compat.model.library;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.model.TextureStore;
import com.ysmef.compat.ysm.YsmModelPackage;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/** Disk cache integrity and source fingerprints; collection belongs to GeneratedCacheMaintenance. */
final class GeneratedModelCache {
    private final Path meshDir;
    private final Path runtimeDir;
    private final TextureVerifier textureVerifier;

    @FunctionalInterface
    interface TextureVerifier {
        boolean verify(ResourceLocation location, long size, String hash);
    }

    GeneratedModelCache(Path meshDir, Path runtimeDir) {
        this(meshDir, runtimeDir, TextureStore::verifyTextureCache);
    }

    GeneratedModelCache(Path meshDir, Path runtimeDir, TextureVerifier textureVerifier) {
        this.meshDir = meshDir;
        this.runtimeDir = runtimeDir;
        this.textureVerifier = textureVerifier;
    }

    /**
     * Cheap metadata fingerprint check for one model; a mismatch falls back to
     * the content fingerprint (mirrors the old whole-set gate). A sig-only
     * refresh updates the caller's private entry. The caller persists it after
     * output verification and the load-generation check.
     */
    boolean fingerprintMatches(String modelId, JsonObject modelEntry) {
        try {
            String skin = modelEntry.has("skinSig") ? modelEntry.get("skinSig").getAsString() : "";
            if (!LocalSkinProfile.read(modelId).signature().equals(skin)) return false;
            if (modelEntry.get("sig").getAsLong() == YsmModelPackage.fingerprint(modelId)) {
                return true;
            }
            long contentFingerprint = YsmModelPackage.contentFingerprint(modelId);
            if (contentFingerprint != -1L && contentFingerprint == modelEntry.get("csig").getAsLong()) {
                long refreshed = YsmModelPackage.fingerprint(modelId);
                if (refreshed != -1L) {
                    modelEntry.addProperty("sig", refreshed);
                }
                return true;
            }
            return false;
        } catch (Exception e) {
            // A verification that failed is treated exactly like one that answered "no": the model is
            // re-converted, which is the right recovery either way. Only one of the two is worth
            // knowing about, and it used to be silent.
            YSMEpicFightCompat.LOGGER.debug(
                    "YSM-EF Compat: could not verify a cached manifest entry, re-converting: {}", e.toString());
            return false;
        }
    }

    /**
     * Verify every generated output of one model (mesh JSON, runtime JSON and
     * cached texture bytes) against the manifest hashes/sizes.
     */
    boolean verifyModelOutputs(JsonObject modelEntry) {
        try {
            String meshName = modelEntry.get("mesh").getAsString();
            if (!hashMatches(meshDir.resolve(meshName + ".json"),
                    modelEntry.get("msize").getAsLong(), modelEntry.get("mhash").getAsString())) {
                return false;
            }
            if (!hashMatches(runtimeDir.resolve(meshName + ".json"),
                    modelEntry.get("rsize").getAsLong(), modelEntry.get("rhash").getAsString())) {
                return false;
            }
            if (!modelEntry.has("textures") || !modelEntry.get("textures").isJsonObject()) {
                return false;
            }
            boolean hasDefault = modelEntry.getAsJsonObject("textures").size() == 0;
            String defaultRL = hasDefault ? "" : modelEntry.get("defaultTexture").getAsString();
            for (Map.Entry<String, JsonElement> texEntry : modelEntry.getAsJsonObject("textures").entrySet()) {
                JsonObject tex = texEntry.getValue().getAsJsonObject();
                if (!tex.has("rl") || !tex.has("hash") || !tex.has("size")) {
                    return false;
                }
                hasDefault |= defaultRL.equals(tex.get("rl").getAsString());
                if (!textureVerifier.verify(ResourceLocation.parse(tex.get("rl").getAsString()),
                        tex.get("size").getAsLong(), tex.get("hash").getAsString())) {
                    return false;
                }
            }
            return hasDefault;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hashMatches(Path file, long expectedSize, String expectedHash) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) != expectedSize) {
                return false;
            }
            return sha256Hex(file).equals(expectedHash);
        } catch (IOException e) {
            return false;
        }
    }

    static String sha256Hex(Path file) throws IOException {
        return sha256Hex(Files.readAllBytes(file));
    }

    static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

}
