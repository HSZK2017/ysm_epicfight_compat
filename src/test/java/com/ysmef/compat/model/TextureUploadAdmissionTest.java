package com.ysmef.compat.model;

import com.ysmef.compat.util.ByteBudget;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class TextureUploadAdmissionTest {
    @Test
    void oversizedImageIsRejectedBeforeNativeDecodeAndCannotBecomeASynchronousEfFallback() throws Exception {
        String model = "test-oversized-texture-admission";
        ResourceLocation location = TextureStore.locationOf(model, "skin");
        byte[] header = ByteBuffer.allocate(24).put((byte) 0x89).put("PNG".getBytes())
                .position(16).putInt(16384).putInt(16384).array();
        try {
            TextureStore.registerTexture(model, "skin", location, header, null);
            TextureStore.ensureTextureUploaded(location);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (((Map<?, ?>) field("PENDING_TEXTURE_DECODES")).containsKey(location)
                    && System.nanoTime() < deadline) Thread.sleep(5);
            // No LWJGL/GL context is present: reaching the native decoder would fail this contract.
            assertEquals(tokens().get(location), failures().get(location));
            assertFalse(TextureStore.isTextureUploaded(location));
            assertEquals("minecraft:missingno", TextureStore.drawableTexture(location).toString());
            assertEquals(0, ((ByteBudget) field("DECODED_BYTES")).used());
            assertFalse(((Map<?, ?>) field("PENDING_TEXTURE_DECODES")).containsKey(location));

            Long oldToken = tokens().get(location);
            TextureStore.registerTexture(model, "skin", location, new byte[4], new int[]{1, 1, -1});
            assertNotEquals(oldToken, tokens().get(location));
            assertFalse(failures().containsKey(location), "replacement must revoke a previous decode failure");
            uploaded().put(location, oldToken); // old GL completion races a replacement
            assertFalse(TextureStore.isTextureUploaded(location));
            assertEquals("minecraft:missingno", TextureStore.drawableTexture(location).toString());
        } finally {
            TextureStore.releaseTexturesOfModel(model);
        }
    }

    @Test
    void rejectedRegistrationDoesNotPoisonSiblingsOrTheNextGeneration() throws Exception {
        String model = "rejected-skin-generation";
        var skin = TextureStore.locationOf(model, "skin");
        var sibling = TextureStore.locationOf(model, "other");
        try {
            TextureStore.registerTexture(model, "skin", skin, new byte[]{1}, null, false, true);
            TextureStore.registerTexture(model, "other", sibling, new byte[4], new int[]{1, 1, -1}, true, false);
            assertEquals(tokens().get(skin), failures().get(skin));
            assertFalse(failures().containsKey(sibling));
            assertEquals("minecraft:missingno", TextureStore.drawableTexture(skin).toString());
            TextureStore.registerTexture(model, "skin", skin, new byte[4], new int[]{1, 1, -1}, true, true);
            assertFalse(failures().containsKey(skin));
        } finally {
            TextureStore.releaseTexturesOfModel(model);
        }
    }

    @SuppressWarnings("unchecked") private static Map<ResourceLocation, Long> tokens() throws Exception {
        return (Map<ResourceLocation, Long>) field("TEXTURE_TOKENS");
    }
    @SuppressWarnings("unchecked") private static Map<ResourceLocation, Long> failures() throws Exception {
        return (Map<ResourceLocation, Long>) field("FAILED_TEXTURES");
    }
    @SuppressWarnings("unchecked") private static Map<ResourceLocation, Long> uploaded() throws Exception {
        return (Map<ResourceLocation, Long>) field("UPLOADED_TEXTURES");
    }
    private static Object field(String name) throws Exception {
        var field = TextureStore.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
}
