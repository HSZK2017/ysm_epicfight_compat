package com.ysmef.compat.model;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class TextureCodecTest {
    private static final ResourceLocation SKIN = TextureStore.locationOf("codec-test", "variant");
    // Synthetic solid 4x4 RGBA (220,57,23,128). AVIF colour conversion rounds blue to 22.
    private static final byte[] WEBP = Base64.getDecoder().decode(
            "UklGRh4AAABXRUJQVlA4TBEAAAAvA8AAEAfQnHL3ooCBiOh/AAA=");
    private static final byte[] AVIF = Base64.getDecoder().decode(
            "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUEAAAGGbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAA"
                    + "AAAAAAAAAAAOcGl0bQAAAAAAAQAAACxpbG9jAAAAAEQAAAIAAQAAAAEAAAG8AAAAIAACAAAAAQAAAa4AAAAOAAAAQmlpbmYA"
                    + "AAAAAAIAAAAaaW5mZQIAAAAAAQAAYXYwMUNvbG9yAAAAABppbmZlAgAAAAACAABhdjAxQWxwaGEAAAAAGmlyZWYAAAAAAAAA"
                    + "DmF1eGwAAgABAAEAAADDaXBycAAAAJ1pcGNvAAAAFGlzcGUAAAAAAAAABAAAAAQAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOB"
                    + "IAAAAAAAE2NvbHJuY2x4AAEADQAGgAAAAA5waXhpAAAAAAEIAAAADGF2MUOBABwAAAAAOGF1eEMAAAAAdXJuOm1wZWc6bXBl"
                    + "Z0I6Y2ljcDpzeXN0ZW1zOmF1eGlsaWFyeTphbHBoYQAAAAAeaXBtYQAAAAAAAAACAAEEAQKDBAACBAEFhgcAAAA2bWRhdBIA"
                    + "CgUYBH2FQDIDEAAMEgAKCDgEfYQENBpAMhIQAAAAD/pCqfTHqTXJEp7MypQ=");

    @Test
    void bundledDecodersPreserveAlphaAndChannelOrder() throws IOException {
        assertPixels(WEBP, null, 4, 4, 0x801739dc);
        assertPixels(AVIF, null, 4, 4, 0x801639dc);
    }

    @Test
    void exactRawMetadataWinsOverJpegOrBmpLookingPixels() throws IOException {
        for (int pixel : new int[]{0xff00d8ff, 0xff004d42, 0x474e5089}) {
            byte[] raw = {(byte) pixel, (byte) (pixel >> 8), (byte) (pixel >> 16), (byte) (pixel >> 24)};
            assertPixels(raw, new int[]{1, 1, -1}, 1, 1, pixel);
        }
    }

    @Test
    void packCopiesAreActualPngAndMatchDynamicPixels(@TempDir Path temp) throws IOException {
        var bmp = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        bmp.setRGB(0, 0, 0xffda4822);
        for (String format : new String[]{"bmp", "jpeg", "png"}) {
            var out = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(bmp, format, out));
            byte[] bytes = out.toByteArray();
            if (format.equals("bmp")) assertPixels(bytes, null, 3, 2, 0xff2248da);
            checkPack(temp, bytes, null);
        }
        checkPack(temp, WEBP, null);
        checkPack(temp, AVIF, null);
        checkPack(temp, new byte[]{-1, -40, 5, -1, 6, 7, 8, 9}, new int[]{2, 1, -1});
    }

    @Test
    void brokenAndUnknownPayloadsAreNotInventedAsSquareTextures() {
        for (byte[] bytes : new byte[][]{new byte[16], Arrays.copyOf(WEBP, 20), Arrays.copyOf(AVIF, 24),
                new byte[]{0,0,0,16, 'f','t','y','p', 'm','p','4','2',0,0,0,0}}) {
            assertThrows(IOException.class, () -> TextureDimensions.decodedBytes(bytes, null));
        }
        assertThrows(IOException.class, () -> TextureDimensions.decodedBytes(new byte[16], new int[]{4, 4, -1}));
    }

    @Test
    void nativePngReadRequiresCompleteEncodedChunks() throws IOException {
        byte[] valid = pixel(0xff033dfa);
        byte[] wrongCrc = valid.clone();
        wrongCrc[29] ^= 1;
        for (byte[] damaged : new byte[][]{Arrays.copyOf(valid, 24), Arrays.copyOf(valid, valid.length - 1), wrongCrc}) {
            assertThrows(IOException.class, () -> TextureDecoder.decodeTexture(SKIN, damaged, null));
        }
        assertPixels(valid, null, 1, 1, 0xfffa3d03);
    }

    @TempDir Path temp;

    @Test
    void brokenSkinsInvalidateOnlyOnPublishAndRecoverOnReplacement() throws Exception {
        var skin = TextureStore.locationOf("publication-" + temp.getFileName(), "swap");
        Path target = TextureStore.PACK_ROOT.resolve("assets").resolve(skin.getNamespace()).resolve(skin.getPath());
        Path cache = TextureStore.PACK_ROOT.resolveSibling("texturecache").resolve(skin.getNamespace()).resolve(skin.getPath());
        byte[] red = pixel(0xffff0000);
        byte[] blue = pixel(0xff0000ff);
        try {
            for (byte[] damaged : new byte[][]{Arrays.copyOf(red, 24), Arrays.copyOf(WEBP, 24)}) {
                try (var files = new GeneratedPack.StagedFiles(temp)) {
                    assertTrue(TextureStore.stageTexture(files, skin, red, null));
                    files.publish();
                }
                assertArrayEquals(red, Files.readAllBytes(target));
                try (var abandoned = new GeneratedPack.StagedFiles(temp)) {
                    assertFalse(TextureStore.stageTexture(abandoned, skin, damaged, null));
                }
                assertArrayEquals(red, Files.readAllBytes(target));
                assertArrayEquals(red, TextureStore.readTextureCache(skin));
                try (var files = new GeneratedPack.StagedFiles(temp)) {
                    assertFalse(TextureStore.stageTexture(files, skin, damaged, null));
                    files.publish();
                }
                assertFalse(Files.exists(target), "old pack image survived a failed replacement");
                assertArrayEquals(damaged, TextureStore.readTextureCache(skin));
                Files.write(target, red); // old installation restored a stale PNG
                try (var files = new GeneratedPack.StagedFiles(temp)) {
                    assertFalse(TextureStore.stagePackTexture(files, skin, TextureStore.readTextureCache(skin), null, false));
                    files.publish();
                }
                assertFalse(Files.exists(target));
                try (var files = new GeneratedPack.StagedFiles(temp)) {
                    assertTrue(TextureStore.stageTexture(files, skin, blue, null));
                    files.publish();
                }
                assertArrayEquals(blue, TextureStore.readTextureCache(skin));
                assertPixels(Files.readAllBytes(target), null, 1, 1, 0xffff0000);
            }
        } finally {
            Files.deleteIfExists(target);
            Files.deleteIfExists(cache);
        }
    }

    private static byte[] pixel(int argb) throws IOException {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, argb);
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        return bytes.toByteArray();
    }

    private static void assertPixels(byte[] bytes, int[] info, int width, int height, int abgr) throws IOException {
        assertEquals(width * height * 4L, TextureDimensions.decodedBytes(bytes, info));
        try (var image = TextureDecoder.decodeTexture(SKIN, bytes, info)) {
            assertNotNull(image);
            assertEquals(width, image.getWidth());
            assertEquals(height, image.getHeight());
            assertEquals(abgr, image.getPixelRGBA(0, 0));
        }
    }

    private static void checkPack(Path temp, byte[] bytes, int[] info) throws IOException {
        try (var files = new GeneratedPack.StagedFiles(temp);
             var dynamic = TextureDecoder.decodeTexture(SKIN, bytes, info)) {
            TextureStore.stagePackTexture(files, SKIN, bytes, info, true);
            Path target = TextureStore.PACK_ROOT.resolve("assets").resolve(SKIN.getNamespace()).resolve(SKIN.getPath());
            Path staged = files.stage(target.normalize());
            byte[] packed = Files.readAllBytes(staged);
            assertEquals(TextureDimensions.Format.PNG, TextureDimensions.format(packed, null));
            try (var image = NativeImage.read(Files.newInputStream(staged))) {
                assertEquals(dynamic.getWidth(), image.getWidth());
                assertEquals(dynamic.getHeight(), image.getHeight());
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        assertEquals(dynamic.getPixelRGBA(x, y), image.getPixelRGBA(x, y));
                    }
                }
            }
        }
    }
}
