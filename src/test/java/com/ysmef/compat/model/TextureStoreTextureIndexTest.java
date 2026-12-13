package com.ysmef.compat.model;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Locks the F10 texture-lookup contract: exact texture name first, then the
 * model's first registered texture as the fallback - the same observable result
 * the old {@code modelId + "#" + textureName} table plus whole-table prefix scan
 * produced, but through the per-model index.
 *
 * <p>Pure registration-table logic: no GL, no Minecraft bootstrap (registerTexture
 * only fills the static maps).
 */
class TextureStoreTextureIndexTest {

    private static ResourceLocation rl(String path) {
        return ResourceLocation.fromNamespaceAndPath("ysm_epicfight_compat", "textures/" + path + ".png");
    }

    @Test
    void exactNameWinsAndUnknownNameFallsBackToTheFirstRegisteredTexture() {
        String model = "perf-index-model";
        ResourceLocation skin = rl("perf-index-model/skin");
        ResourceLocation armor = rl("perf-index-model/armor");
        try {
            TextureStore.registerTexture(model, "skin", skin, new byte[]{1}, new int[]{1, 1, -1});
            TextureStore.registerTexture(model, "armor", armor, new byte[]{2}, new int[]{1, 1, -1});

            assertSame(skin, TextureStore.findTexture(model, "skin"));
            assertSame(armor, TextureStore.findTexture(model, "armor"));
            assertSame(skin, TextureStore.findTexture(model, "unknown"),
                    "an unknown texture name keeps the model's first-texture fallback");
            assertSame(skin, TextureStore.findTexture(model, null),
                    "a null texture name takes the same fallback (the old key was modelId + '#null')");
            assertNull(TextureStore.findTexture("perf-index-model-absent", "skin"));
        } finally {
            TextureStore.releaseTexturesOfModel(model);
        }
        assertNull(TextureStore.findTexture(model, "skin"), "eviction drops the per-model index");
        assertNull(TextureStore.findTexture(model, "unknown"));
    }

    @Test
    void folderSkinsResolveTheirOwnFilenameBeforeTheFirstTextureFallback() {
        String model = "folder-texture-alias";
        ResourceLocation first = rl("folder/default"), second = rl("folder/alternate"), exact = rl("folder/exact");
        try {
            TextureStore.registerTexture(model, "default", first, new byte[4], null);
            TextureStore.registerTexture(model, "outfit.blue", second, new byte[4], null);
            assertSame(second, TextureStore.findTexture(model, "outfit.blue.png"));
            assertSame(second, TextureStore.findTexture(model, "textures/outfit.blue.WEBP"));
            assertSame(second, TextureStore.findTexture(model, "textures\\outfit.blue.avif"));
            assertSame(first, TextureStore.findTexture(model, "outfit.blue.unknown"));
            TextureStore.registerTexture(model, "outfit.blue.png", exact, new byte[4], null);
            assertSame(exact, TextureStore.findTexture(model, "outfit.blue.png"));
        } finally {
            TextureStore.releaseTexturesOfModel(model);
        }
    }

    @Test
    void reRegisteringATextureNameKeepsItsIndexSlotAndUpdatesTheLocation() {
        String model = "perf-index-reregister";
        ResourceLocation oldSkin = rl("perf-index-reregister/skin");
        ResourceLocation armor = rl("perf-index-reregister/armor");
        ResourceLocation newSkin = rl("perf-index-reregister/skin-v2");
        try {
            TextureStore.registerTexture(model, "skin", oldSkin, new byte[]{1}, new int[]{1, 1, -1});
            TextureStore.registerTexture(model, "armor", armor, new byte[]{2}, new int[]{1, 1, -1});
            // Re-registration replaces the value in place, so "skin" stays the
            // model's first texture for fallback purposes.
            TextureStore.registerTexture(model, "skin", newSkin, new byte[]{3}, new int[]{1, 1, -1});

            assertSame(newSkin, TextureStore.findTexture(model, "skin"));
            assertSame(newSkin, TextureStore.findTexture(model, "unknown"));
        } finally {
            TextureStore.releaseTexturesOfModel(model);
        }
    }

    @Test
    void legacyReplaceAllSnapshotIsParsedIntoThePerModelIndex() {
        ResourceLocation a = rl("perf-index-snapshot/a");
        ResourceLocation b = rl("perf-index-snapshot/b");
        ResourceLocation other = rl("perf-index-snapshot-other/c");

        Map<String, ResourceLocation> locations = new LinkedHashMap<>();
        locations.put("perf-index-snapshot#a", a);
        locations.put("perf-index-snapshot#b", b);
        locations.put("perf-index-snapshot-other#c", other);
        Map<String, byte[]> data = new LinkedHashMap<>();
        data.put(a.toString(), new byte[]{1});
        data.put(b.toString(), new byte[]{2});
        data.put(other.toString(), new byte[]{3});
        Map<String, int[]> info = new LinkedHashMap<>();
        info.put(a.toString(), new int[]{1, 1, -1});
        info.put(b.toString(), new int[]{1, 1, -1});
        info.put(other.toString(), new int[]{1, 1, -1});

        TextureStore.replaceAll(locations, data, info);

        assertSame(a, TextureStore.findTexture("perf-index-snapshot", "a"));
        assertSame(b, TextureStore.findTexture("perf-index-snapshot", "b"));
        assertSame(other, TextureStore.findTexture("perf-index-snapshot-other", "c"));
        assertSame(a, TextureStore.findTexture("perf-index-snapshot", "unknown"),
                "insertion order of the legacy key map is preserved per model");
        assertNull(TextureStore.findTexture("perf-index-nonexistent", "a"),
                "an unknown model id has no fallback");

        TextureStore.releaseTexturesOfModel("perf-index-snapshot");
        TextureStore.releaseTexturesOfModel("perf-index-snapshot-other");
        assertNull(TextureStore.findTexture("perf-index-snapshot", "a"));
    }
}
