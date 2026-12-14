package com.ysmef.compat.model;

import java.io.IOException;

/** Reads allocation dimensions without decoding pixels or touching GL. */
final class TextureDimensions {
    private TextureDimensions() {}

    static long rgbaBytes(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || (long) width * height > Long.MAX_VALUE / 4) {
            throw new IOException("Invalid texture dimensions: " + width + "x" + height);
        }
        return (long) width * height * 4;
    }

    enum Format { RAW, PNG, JPEG, BMP, WEBP, AVIF, UNKNOWN }

    /** Legacy pixels can start with *any* byte signature, even FF D8 or BM. */
    static Format format(byte[] data, int[] info) {
        if (info != null && info.length >= 3 && info[2] == -1 && info[0] > 0 && info[1] > 0
                && data.length % 4 == 0 && (long) info[0] * info[1] == data.length / 4) return Format.RAW;
        if (data.length >= 4 && data[0] == (byte) 0x89 && tag(data, 1, "PNG")) return Format.PNG;
        if (data.length >= 2 && data[0] == (byte) 0xff && data[1] == (byte) 0xd8) return Format.JPEG;
        if (tag(data, 0, "BM")) return Format.BMP;
        if (tag(data, 0, "RIFF") && tag(data, 8, "WEBP")) return Format.WEBP;
        if (tag(data, 4, "ftyp")) {
            long length = Integer.toUnsignedLong(be32(data, 0));
            int start = 8;
            if (length == 1 && data.length >= 16) {
                length = ((long) be32(data, 8) << 32) | Integer.toUnsignedLong(be32(data, 12));
                start = 16;
            }
            long end = length == 0 ? data.length : Math.min(data.length, length);
            for (int pos = start; pos <= end - 4; pos += 4) {
                if (pos != start + 4 && (tag(data, pos, "avif") || tag(data, pos, "avis"))) return Format.AVIF;
            }
        }
        return Format.UNKNOWN;
    }

    // WebP RIFF layout: https://developers.google.com/speed/webp/docs/riff_container
    static long decodedBytes(byte[] data, int[] info) throws IOException {
        Format format = format(data, info);
        if (format == Format.RAW) return data.length;
        if (format == Format.PNG && data.length >= 24) {
            return rgbaBytes(be32(data, 16), be32(data, 20));
        }
        if (format == Format.BMP && data.length >= 26) {
            int header = le32(data, 14);
            if (header == 12) {
                return rgbaBytes(le16(data, 18), le16(data, 20));
            }
            if (header >= 40 && header <= data.length - 14) {
                return rgbaBytes(le32(data, 18), Math.abs(le32(data, 22)));
            }
            throw new IOException("Invalid BMP header");
        }
        if (format == Format.JPEG) {
            int p = 2;
            while (p + 3 < data.length) {
                if ((data[p++] & 255) != 255) break;
                while (p < data.length && (data[p] & 255) == 255) p++;
                if (p >= data.length) break;
                int marker = data[p++] & 255;
                if (marker == 0xd9 || marker == 0xda) break;
                if (marker == 1 || marker >= 0xd0 && marker <= 0xd8) continue;
                if (p + 2 > data.length) break;
                int length = u16(data, p);
                if (length < 2 || length > data.length - p) break;
                if (marker >= 0xc0 && marker <= 0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc
                        && length >= 7) {
                    return rgbaBytes(u16(data, p + 5), u16(data, p + 3));
                }
                p += length;
            }
            throw new IOException("JPEG dimensions unavailable");
        }
        if (format == Format.WEBP) {
            for (int p = 12; p + 8 <= data.length;) {
                long length = Integer.toUnsignedLong(le32(data, p + 4));
                int start = p + 8;
                if (length > data.length - start) break;
                if (tag(data, p, "VP8X") && length >= 10) {
                    return rgbaBytes(le24(data, start + 4) + 1, le24(data, start + 7) + 1);
                }
                if (tag(data, p, "VP8L") && length >= 5 && data[start] == 0x2f) {
                    int bits = le32(data, start + 1);
                    return rgbaBytes((bits & 0x3fff) + 1, ((bits >>> 14) & 0x3fff) + 1);
                }
                if (tag(data, p, "VP8 ") && length >= 10) {
                    return rgbaBytes((data[start + 6] & 255 | (data[start + 7] & 255) << 8) & 0x3fff,
                            (data[start + 8] & 255 | (data[start + 9] & 255) << 8) & 0x3fff);
                }
                long next = start + length + (length & 1);
                if (next > data.length) break;
                p = (int) next;
            }
            throw new IOException("WebP dimensions unavailable");
        }
        if (format == Format.AVIF) {
            long largest = spatialExtents(data, 0, data.length, 0);
            if (largest > 0) return largest;
            throw new IOException("AVIF dimensions unavailable");
        }
        throw new IOException("Unsupported or truncated texture (" + format + ", " + data.length + " bytes)");
    }

    // AVIF image spatial extents: https://aomediacodec.github.io/av1-avif/#image-spatial-extents-property
    // Traverse boxes, not arbitrary compressed mdat bytes that might happen to contain "ispe".
    private static long spatialExtents(byte[] data, int begin, int end, int depth) throws IOException {
        if (depth > 16) throw new IOException("AVIF property nesting exceeds limit");
        long largest = 0;
        for (int box = begin; box + 8 <= end;) {
            long size = Integer.toUnsignedLong(be32(data, box));
            int header = 8;
            if (size == 1) {
                if (end - box < 16) throw new IOException("Truncated AVIF extended box");
                size = ((long) be32(data, box + 8) << 32) | Integer.toUnsignedLong(be32(data, box + 12));
                header = 16;
            } else if (size == 0) size = end - box;
            if (size < header || size > end - box) throw new IOException("Invalid AVIF box size");
            int payload = box + header;
            int limit = box + (int) size;
            if (tag(data, box + 4, "ispe")) {
                if (limit - payload < 12) throw new IOException("Truncated AVIF spatial extent");
                largest = Math.max(largest, rgbaBytes(be32(data, payload + 4), be32(data, payload + 8)));
            } else if (tag(data, box + 4, "meta")) {
                if (limit - payload < 4) throw new IOException("Truncated AVIF meta flags");
                largest = Math.max(largest, spatialExtents(data, payload + 4, limit, depth + 1));
            } else if (tag(data, box + 4, "iprp") || tag(data, box + 4, "ipco")) {
                largest = Math.max(largest, spatialExtents(data, payload, limit, depth + 1));
            }
            box = limit;
        }
        return largest;
    }

    /** Native decoders may tolerate a partial stream. Check the actual encoded byte range first. */
    static void validatePng(byte[] data) throws IOException {
        if (!tag(data, 0, "\u0089PNG\r\n\u001a\n") || data.length < 33
                || be32(data, 8) != 13 || !tag(data, 12, "IHDR")) {
            throw new IOException("Missing or truncated PNG header");
        }
        boolean pixels = false;
        var crc = new java.util.zip.CRC32();
        for (int p = 8; p <= data.length - 12;) {
            int length = be32(data, p);
            if (length < 0 || length > data.length - p - 12) throw new IOException("Truncated PNG chunk");
            // Only critical chunks participate in the decoded image. Ignore ancillary metadata CRCs.
            if ((data[p + 4] & 0x20) == 0) {
                crc.reset();
                crc.update(data, p + 4, length + 4);
                if ((int) crc.getValue() != be32(data, p + 8 + length)) throw new IOException("Invalid PNG chunk CRC");
            }
            if (tag(data, p + 4, "IDAT") && length > 0) pixels = true;
            if (tag(data, p + 4, "IEND")) {
                if (length == 0 && pixels) return;
                throw new IOException("Invalid PNG end or missing image data");
            }
            p += length + 12;
        }
        throw new IOException("Missing PNG end");
    }

    private static boolean tag(byte[] b, int p, String tag) {
        if (p < 0 || p + tag.length() > b.length) return false;
        for (int i = 0; i < tag.length(); i++) if ((b[p + i] & 255) != tag.charAt(i)) return false;
        return true;
    }

    private static int u16(byte[] b, int p) { return (b[p] & 255) << 8 | b[p + 1] & 255; }
    private static int be32(byte[] b, int p) { return u16(b, p) << 16 | u16(b, p + 2); }
    private static int le16(byte[] b, int p) { return b[p] & 255 | (b[p + 1] & 255) << 8; }
    private static int le24(byte[] b, int p) { return b[p] & 255 | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16; }
    private static int le32(byte[] b, int p) { return le24(b, p) | (b[p + 3] & 255) << 24; }
}
