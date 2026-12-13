package com.ysmef.compat.ysm;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-place binary decode must produce exactly the bytes the copying variant produces, and the
 * copying variant must stay non-destructive. Added with the peak-memory fix: skipping the
 * whole-payload copies is only safe if the decoded result is bit-identical, so this pins that.
 */
class YsmFileCryptoInPlaceTest {

    private static byte[] payload(int size, long seed) {
        byte[] payload = new byte[size];
        new Random(seed).nextBytes(payload);
        return payload;
    }

    @Test
    void inPlaceDecodeMatchesTheCopyingVariant() {
        for (byte[] payload : new byte[][]{
                "small payload".getBytes(StandardCharsets.UTF_8),
                payload(4096, 0x59534750L),
                // Large enough to span several rolling XChaCha20 rounds, so the state update after
                // each decrypted chunk is exercised on the in-place path too.
                payload(300_000, 0xA1B2C3D4L)}) {
            byte[] container = YsmContainerFixtures.binary(payload);

            byte[] expected = YsmFileCrypto.decryptYsmFile(container);

            byte[] mutated = container.clone();
            byte[] actual = YsmFileCrypto.decryptYsmFileInPlace(mutated, false);

            assertArrayEquals(expected, actual,
                    "the in-place decode must be bit-identical to the copying one");
            assertArrayEquals(payload, actual);
            assertFalse(Arrays.equals(container, mutated),
                    "the destructive variant is documented to consume its input");
        }
    }

    @Test
    void theCopyingVariantDoesNotMutateItsInput() {
        byte[] container = YsmContainerFixtures.binary("payload".getBytes(StandardCharsets.UTF_8));
        byte[] before = container.clone();

        YsmFileCrypto.decryptYsmFile(container);

        assertArrayEquals(before, container,
                "decryptYsmFile is the non-destructive API; callers keep using the bytes");
    }

    @Test
    void theInPlaceVariantStillRejectsACorruptedContainer() {
        byte[] container = YsmContainerFixtures.binary("payload".getBytes(StandardCharsets.UTF_8));
        // Flip one byte of the encrypted payload, just before the 64-byte tail: the header, the
        // version word and the tail itself still parse, so the only thing wrong with the file is
        // the CityHash it carries - the integrity check must answer with that reason.
        container[container.length - 64 - 1] ^= 0x40;
        byte[] mutated = container.clone();

        IllegalArgumentException inPlace = assertThrows(IllegalArgumentException.class,
                () -> YsmFileCrypto.decryptYsmFileInPlace(mutated, false));
        IllegalArgumentException copying = assertThrows(IllegalArgumentException.class,
                () -> YsmFileCrypto.decryptYsmFile(container));

        assertEquals(copying.getMessage(), inPlace.getMessage(),
                "both entry points must report the same reason for the same bad file");
        assertTrue(copying.getMessage().contains("hash mismatch"), copying.getMessage());
    }

    @Test
    void legacyDecodeDoesNotNeedACopyOfTheBody() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("main.json", "{}".getBytes(StandardCharsets.UTF_8));
        files.put("texture.png", new byte[]{1, 2, 3, 4});
        byte[] container = YsmContainerFixtures.legacy(YsmFileCrypto.CONTAINER_LEGACY_II, files);
        byte[] before = container.clone();

        Map<String, byte[]> decoded = YsmFileCrypto.decryptLegacyYsmFile(container);

        assertArrayEquals(files.get("main.json"), decoded.get("main.json"));
        assertArrayEquals(before, container,
                "the legacy reader streams the entry bytes out of the caller's array and must not mutate it");
    }
}
