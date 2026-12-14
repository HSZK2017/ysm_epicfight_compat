package com.ysmef.compat.model;

import com.mojang.blaze3d.platform.NativeImage;
import com.ysmef.compat.YSMEpicFightCompat;
import net.minecraft.resources.ResourceLocation;
import org.glavo.avif.AvifImageReader;
import org.glavo.webp.WebPImageReader;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.IntBuffer;

/** CPU-only decoding. Cache restoration and dynamic uploads must agree on the exact pixels. */
final class TextureDecoder {
    private TextureDecoder() {}

    /**
     * One-time full scan of the decoded texture for translucent pixels
     * (alpha &lt; 253). Runs on the texture decode worker thread (see
     * ensureTextureUploaded) - every pixel is checked, because a strided
     * sampling misses small translucent regions (hair strands, gradients) and
     * the GPU path's first pass then discards them (alphaMode == 1).
     */
    static boolean hasTranslucentPixels(NativeImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (((image.getPixelRGBA(x, y) >>> 24) & 0xFF) < 253) {
                    return true;
                }
            }
        }
        return false;
    }

    static NativeImage decodeTexture(ResourceLocation location, byte[] data, int[] info) throws IOException {
        long expected = TextureDimensions.decodedBytes(data, info);
        var format = TextureDimensions.format(data, info);
        if (format == TextureDimensions.Format.PNG) TextureDimensions.validatePng(data);
        return switch (format) {
            case PNG, JPEG -> NativeImage.read(new ByteArrayInputStream(data));
            case RAW -> raw(data, info[0], info[1]);
            case BMP -> buffered(ImageIO.read(new ByteArrayInputStream(data)), expected);
            case WEBP, AVIF -> compressed(location, data, format, expected);
            case UNKNOWN -> throw new IOException("Unsupported texture " + location);
        };
    }

    static boolean isRiffWebp(byte[] data) {
        return TextureDimensions.format(data, null) == TextureDimensions.Format.WEBP;
    }

    static boolean isFtypAvif(byte[] data) {
        return TextureDimensions.format(data, null) == TextureDimensions.Format.AVIF;
    }

    private static NativeImage compressed(ResourceLocation location, byte[] data,
                                          TextureDimensions.Format format, long expected) throws IOException {
        try {
            // Read the first frame only. A player skin is a static texture and may contain many frames.
            if (format == TextureDimensions.Format.WEBP) {
                try (var reader = WebPImageReader.open(new ByteArrayInputStream(data))) {
                    checkSize(reader.getWidth(), reader.getHeight(), expected);
                    var frame = reader.readNextFrame();
                    if (frame == null) throw new IOException("Empty WebP image");
                    return argb(frame.getWidth(), frame.getHeight(), frame.getArgbPixels(), expected);
                }
            }
            try (var reader = AvifImageReader.open(data)) {
                var size = reader.info();
                checkSize(size.width(), size.height(), expected);
                var frame = reader.readFrame(0);
                if (frame == null) throw new IOException("Empty AVIF image");
                return argb(frame.width(), frame.height(), frame.intPixelBuffer(), expected);
            }
        } catch (IOException | RuntimeException | LinkageError primary) {
            // Preserve the forks' existing ImageStream path for files rejected by the bundled codecs.
            String decoder = format == TextureDimensions.Format.WEBP
                    ? "rip.ysm.imagestream.webp.WebpDecoder" : "rip.ysm.imagestream.avif.AvifDecoder";
            BufferedImage image;
            try {
                Class<?> type = Class.forName(decoder, true, TextureDecoder.class.getClassLoader());
                image = (BufferedImage) type.getMethod("read", byte[].class)
                        .invoke(type.getDeclaredConstructor().newInstance(), (Object) data);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException fallback) {
                if (!(fallback instanceof ClassNotFoundException)) primary.addSuppressed(fallback);
                throw new IOException("Could not decode " + format + " texture " + location, primary);
            }
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: using ImageStream fallback for {} {}", format, location, primary);
            return buffered(image, expected);
        }
    }

    private static void checkSize(int width, int height, long expected) throws IOException {
        if (TextureDimensions.rgbaBytes(width, height) > expected) {
            throw new IOException("Decoded image exceeds its declared extent");
        }
    }

    private static NativeImage raw(byte[] data, int width, int height) {
        // format() already required exactly width * height * 4 bytes.
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        int i = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++, i += 4) {
                image.setPixelRGBA(x, y, (data[i] & 255) | (data[i + 1] & 255) << 8
                        | (data[i + 2] & 255) << 16 | data[i + 3] << 24);
            }
        }
        return image;
    }

    private static NativeImage buffered(BufferedImage image, long expected) throws IOException {
        if (image == null) throw new IOException("Image reader returned no pixels");
        int w = image.getWidth(), h = image.getHeight();
        checkSize(w, h, expected);
        return argb(w, h, IntBuffer.wrap(image.getRGB(0, 0, w, h, null, 0, w)), expected);
    }

    private static NativeImage argb(int w, int h, IntBuffer pixels, long expected) throws IOException {
        checkSize(w, h, expected);
        if (pixels.remaining() != (long) w * h) throw new IOException("Unexpected frame length");
        NativeImage out = new NativeImage(NativeImage.Format.RGBA, w, h, false);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = pixels.get();
                out.setPixelRGBA(x, y, (argb & 0xff00ff00) | ((argb & 255) << 16) | ((argb >>> 16) & 255));
            }
        }
        return out;
    }
}
