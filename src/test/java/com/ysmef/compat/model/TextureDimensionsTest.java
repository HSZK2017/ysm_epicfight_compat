package com.ysmef.compat.model;

import org.junit.jupiter.api.Test;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;

class TextureDimensionsTest {
    @Test
    void avifPropertiesAreReadFromBoxesAndCompressedPayloadCannotPretendToBeAProperty() throws Exception {
        var image = ByteBuffer.allocate(100);
        image.putInt(12).put("ftyp".getBytes()).put("avif".getBytes());
        image.putInt(48).put("meta".getBytes()).putInt(0);
        image.putInt(36).put("iprp".getBytes());
        image.putInt(28).put("ipco".getBytes());
        image.putInt(20).put("ispe".getBytes()).putInt(0).putInt(16).putInt(32);
        image.putInt(40).put("mdat".getBytes());
        image.putInt(20).put("ispe".getBytes()).putInt(0).putInt(-1).putInt(-1);
        assertEquals(16 * 32 * 4, TextureDimensions.decodedBytes(image.array(), null));
    }

    @Test
    void pngAndJpegHeadersMatchActualImageDimensions() throws Exception {
        for (String format : new String[]{"png", "jpeg"}) {
            var output = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(29, 17, BufferedImage.TYPE_INT_RGB), format, output);
            assertEquals(29 * 17 * 4, TextureDimensions.decodedBytes(output.toByteArray(), null), format);
        }
    }

    @Test
    void webpAndAvifExtentCanBeReadWithoutLoadingTheirNativeDecoders() throws Exception {
        var webp = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        webp.put("RIFF".getBytes()).putInt(22).put("WEBPVP8X".getBytes()).putInt(10).putInt(0);
        webp.put(new byte[]{31, 0, 0, 63, 0, 0});
        assertEquals(32 * 64 * 4, TextureDimensions.decodedBytes(webp.array(), null));
        var avif = ByteBuffer.allocate(32);
        avif.putInt(12).put("ftyp".getBytes()).put("avif".getBytes());
        avif.putInt(20).put("ispe".getBytes()).putInt(0).putInt(128).putInt(32);
        assertEquals(128 * 32 * 4, TextureDimensions.decodedBytes(avif.array(), null));
    }

    @Test
    void corruptDimensionsAndNonSquareRawBuffersCannotRequestUnboundedAllocations() throws Exception {
        assertThrows(IOException.class, () -> TextureDimensions.rgbaBytes(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertThrows(IOException.class, () -> TextureDimensions.decodedBytes(new byte[3], null));
        assertThrows(IOException.class, () -> TextureDimensions.rgbaBytes(0, 10));
        assertEquals(128, TextureDimensions.decodedBytes(new byte[128], new int[]{8, 4, -1}));
    }
}
