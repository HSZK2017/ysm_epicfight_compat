package com.ysmef.compat.ysm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link ModelBlob#pack} now sizes its array exactly and writes into it directly (performance finding
 * F8c) instead of growing a {@code ByteArrayOutputStream} and copying it out. That must be invisible on
 * the wire: the packed blob is the unit both sides hash and the server's cache key, so a single changed
 * byte would make every existing client re-download (or, worse, reject) unchanged models. These tests
 * pin {@code pack} byte for byte against the streamed {@link ModelBlob#write} output it replaces.
 */
class ModelBlobPackTest {

    private static final long LIMIT = 16L * 1024 * 1024;

    @TempDir
    Path temp;

    private static Path folderPackage(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("models"));
        Files.createDirectories(dir.resolve("textures"));
        Files.writeString(dir.resolve("ysm.json"), "{\"spec\":2}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("models/main.json"), "{\"bones\":[]}", StandardCharsets.UTF_8);
        Files.write(dir.resolve("textures/skin.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 1, 2, 3});
        return dir;
    }

    private static YsmModelPackage.Located folder(Path dir) {
        return new YsmModelPackage.Located("custom", dir.getParent(), dir, false);
    }

    /** The previous implementation's exact output: stream through {@link ModelBlob#write} and copy out. */
    private static byte[] streamed(YsmModelPackage.Located located) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ModelBlob.write(located, LIMIT, out);
        return out.toByteArray();
    }

    @Test
    void packIsByteIdenticalToTheStreamedSerialization() throws IOException {
        YsmModelPackage.Located source = folder(folderPackage(temp.resolve("src/model")));
        byte[] expected = streamed(source);

        byte[] packed = ModelBlob.pack(source, LIMIT);

        assertArrayEquals(expected, packed);
        assertEquals(expected.length, packed.length, "exact preallocation must not add or drop a byte");
    }

    @Test
    void packKeepsTheHashOfTheSerialization() throws IOException {
        YsmModelPackage.Located source = folder(folderPackage(temp.resolve("src/model")));
        assertEquals(ModelBlob.sha256(source, LIMIT), ModelBlob.sha256(ModelBlob.pack(source, LIMIT)));
    }

    /**
     * The documented layout, hand-built with {@link DataOutputStream} instead of routed through
     * {@code ModelBlob}'s own writer: magic, binary flag, entry count, then per entry
     * {@code writeUTF(path)}, {@code writeLong(length)}, file bytes, with entries sorted by their
     * slash-separated relative path. This is the byte stream every client hashes as the model's
     * identity, so it must never move. (The streamed comparison above cannot catch an edit that changes
     * {@code writeSerialized}, because it shares that method; this test can.)
     */
    @Test
    void thePackedLayoutMatchesTheDocumentedByteFormat() throws IOException {
        Path root = temp.resolve("src");
        Path dir = root.resolve("custom-model");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("ysm.json"), "{\"spec\":2}", StandardCharsets.UTF_8);
        Files.write(dir.resolve("skin.bin"), new byte[] {1, 2, 3});

        YsmModelPackage.Located source = new YsmModelPackage.Located("custom", root, dir, false);

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(expected);
        out.write("YSMEFMB1".getBytes(StandardCharsets.US_ASCII));
        out.writeByte(0);
        out.writeInt(2);
        out.writeUTF("skin.bin");
        out.writeLong(3L);
        out.write(new byte[] {1, 2, 3});
        byte[] manifest = "{\"spec\":2}".getBytes(StandardCharsets.UTF_8);
        out.writeUTF("ysm.json");
        out.writeLong(manifest.length);
        out.write(manifest);
        out.flush();

        assertArrayEquals(expected.toByteArray(), ModelBlob.pack(source, LIMIT));
    }

    @Test
    void binaryPackagesAreByteIdenticalToo() throws IOException {
        Path file = temp.resolve("src/model.ysm");
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[] {'Y', 'S', 'G', 'P', 9, 8, 7, 0, 1, 2});
        YsmModelPackage.Located source = new YsmModelPackage.Located("custom", file.getParent(), file, true);

        assertArrayEquals(streamed(source), ModelBlob.pack(source, LIMIT));
    }

    @Test
    void nonAsciiAndSupplementaryEntryNamesAreSizedLikeWriteUtf() throws IOException {
        // Entry names are arbitrary strings and writeUTF is modified UTF-8 (not standard UTF-8): a
        // supplementary character costs six bytes (two three-byte surrogates), not four. A mismatch
        // would surface only as a wrong exact array size, so compare against the streamed form.
        Path root = temp.resolve("src");
        Path dir = root.resolve("模型-😀");
        Files.createDirectories(dir.resolve("贴图"));
        Files.writeString(dir.resolve("ysm.json"), "{\"spec\":2}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("贴图").resolve("😀-皮肤.png"), "skin", StandardCharsets.UTF_8);
        Files.write(dir.resolve("models.json"), new byte[0]);

        YsmModelPackage.Located source = new YsmModelPackage.Located("custom", root, dir, false);

        assertArrayEquals(streamed(source), ModelBlob.pack(source, LIMIT));
    }

    @Test
    void aPackageWithManyEntriesKeepsTheSameBytes() throws IOException {
        Path dir = temp.resolve("src/many");
        Files.createDirectories(dir.resolve("textures"));
        Files.writeString(dir.resolve("ysm.json"), "{\"spec\":2}", StandardCharsets.UTF_8);
        for (int i = 0; i < 40; i++) {
            Files.write(dir.resolve("textures/skin_" + i + ".png"), new byte[] {(byte) i, (byte) (i + 1)});
        }

        YsmModelPackage.Located source = new YsmModelPackage.Located("custom", dir.getParent(), dir, false);

        assertArrayEquals(streamed(source), ModelBlob.pack(source, LIMIT));
    }

    @Test
    void modifiedUtf8LengthMatchesWriteUtfForEveryCharClass() throws IOException {
        String[] values = {"", "a", "group/model_a", "模型", "\u0000", "\u0001", "\u007F", "\u0080",
                "\u07FF", "\u0800", "😀", "a\u0000b", "\uD800", "textures/皮肤-😀.png"};
        for (String value : values) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            new DataOutputStream(bytes).writeUTF(value);
            assertEquals(bytes.size() - 2, ModelBlob.modifiedUtf8Length(value),
                    "modified UTF-8 length of '" + value + "'");
        }
    }

    @Test
    void packStillRefusesAPackageOverTheSizeLimitBeforeAllocating() {
        YsmModelPackage.Located source;
        try {
            source = folder(folderPackage(temp.resolve("src/model")));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        // The limit applies to file content, exactly as before; pack must fail with the same IOException
        // rather than allocate a (possibly enormous) array first.
        assertThrows(IOException.class, () -> ModelBlob.pack(source, 4));
    }
}
