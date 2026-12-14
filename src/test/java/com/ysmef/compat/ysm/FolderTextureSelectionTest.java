package com.ysmef.compat.ysm;

import com.google.gson.JsonParser;
import com.ysmef.compat.model.TextureStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FolderTextureSelectionTest {
    @TempDir Path dir;

    @Test
    void declaredPathAndCaseSurviveFolderIndexAndRegistration() throws Exception {
        String model = "duplicate-folder-skins";
        String[] names = {"a/skin.png", "b/skin.png", "b/Skin.webp", "plain.png"};
        for (int i = 0; i < names.length; i++) {
            Path path = dir.resolve(names[i]);
            Files.createDirectories(path.getParent());
            Files.write(path, new byte[]{(byte) i});
        }
        var manifest = JsonParser.parseString("""
                ["a/skin.png", {"uv":"b/skin.png"}, "b/Skin.webp", "plain.png", "absent.png"]
                """).getAsJsonArray();
        var skins = new LinkedHashMap<String, byte[]>();
        YsmModelPackage.readFolderTextures(dir, manifest, skins);
        assertEquals(4, skins.size());
        assertArrayEquals(new byte[]{0}, skins.get("a/skin.png"));
        assertArrayEquals(new byte[]{1}, skins.get("b/skin.png"));
        assertArrayEquals(new byte[]{2}, skins.get("Skin"));
        assertArrayEquals(new byte[]{3}, skins.get("plain"));
        assertNotEquals(TextureStore.locationOf(model, "Skin"), TextureStore.locationOf(model, "skin"));
        var constructor = YsmModelPackage.class.getDeclaredConstructor(String.class, YSMGeoModel.class,
                Map.class, Map.class, float.class, float.class, String.class);
        constructor.setAccessible(true);
        var pkg = constructor.newInstance(model, null, skins, Map.of(), 1F, 1F, "b\\skin.png");
        var white = TextureStore.locationOf(model, "b/skin.png");
        assertEquals(white.toString(), TextureStore.defaultTextureOf(model, pkg));
        var other = constructor.newInstance(model, null, skins, Map.of(), 1F, 1F, "textures/plain.png");
        assertEquals(TextureStore.locationOf(model, "plain").toString(), TextureStore.defaultTextureOf(model, other));
        try {
            for (var skin : skins.entrySet()) {
                var location = TextureStore.locationOf(model, skin.getKey());
                TextureStore.registerTexture(model, skin.getKey(), location, skin.getValue(), null, true,
                        location.equals(white));
            }
            assertEquals(white, TextureStore.findTexture(model, null));
            assertEquals(white, TextureStore.findTexture(model, "  "));
            assertEquals(white, TextureStore.findTexture(model, "skin"), "ambiguous stem uses declared default");
            assertEquals(white, TextureStore.findTexture(model, "missing"));
            assertEquals(TextureStore.locationOf(model, "a/skin.png"), TextureStore.findTexture(model, "a\\skin.png"));
            assertEquals(TextureStore.locationOf(model, "Skin"), TextureStore.findTexture(model, "b/Skin.webp"));
        } finally {
            TextureStore.releaseTexturesOfModel(model);
        }
        assertNull(TextureStore.findTexture(model, null));
    }
}
