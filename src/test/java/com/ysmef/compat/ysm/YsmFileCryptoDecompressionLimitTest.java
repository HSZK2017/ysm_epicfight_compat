package com.ysmef.compat.ysm;

import com.github.luben.zstd.Zstd;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the decompression bound of {@link YsmFileCrypto}.
 *
 * <p>The decrypted payload is produced from a package the client may have downloaded
 * from the connected server (default on), and a tiny zstd/deflate frame can expand by
 * thousands of times. The bound has to hold <i>during</i> decompression - checked before
 * each copy, into a buffer that never exceeds it - not after the output has been
 * accumulated, and downloaded packages have to get a much smaller bound than local ones.
 * Regression for the audit finding "16 KiB download can OOM a client".
 */
class YsmFileCryptoDecompressionLimitTest {

    @Test
    void aTinyFrameCannotExpandPastItsBudget() {
        // 40 MiB of zeros: a legitimate payload compresses to a few KiB, which is exactly
        // the shape of the attack (tiny download, huge expansion).
        byte[] payload = new byte[40 << 20];
        byte[] compressed = Zstd.compress(payload);
        assertTrue(compressed.length < (1 << 20),
                "precondition: the 40 MiB payload must fit in a tiny frame, was " + compressed.length + " bytes");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> YsmFileCrypto.zstdDecompress(compressed, 1L << 20),
                "a frame expanding to 40x its budget must be refused by the bound, not decoded");

        assertTrue(String.valueOf(failure.getMessage()).contains("safety limit"),
                "the rejection must name the safety limit: " + failure);
    }

    @Test
    void aPayloadWithinItsBudgetStillDecodes() {
        byte[] payload = new byte[4 << 20];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 31);
        }
        byte[] compressed = Zstd.compress(payload);

        byte[] decoded = YsmFileCrypto.zstdDecompress(compressed, payload.length);

        assertArrayEquals(payload, decoded);
    }

    @Test
    void aDownloadedPackageGetsAMuchSmallerBudgetThanTheLocalDefault() {
        long tinyDownload = YsmFileCrypto.decompressionBudget(15_000L, true);
        assertEquals(32L << 20, tinyDownload,
                "a 15 KB download may expand at most to the 32 MiB floor, not to the 512 MiB local default");

        long bigDownload = YsmFileCrypto.decompressionBudget(8L << 20, true);
        assertTrue(bigDownload <= (256L << 20),
                "a downloaded package is capped at 256 MiB however large the heap is: " + bigDownload);

        long local = YsmFileCrypto.decompressionBudget(15_000L, false);
        assertTrue(local > tinyDownload,
                "a local package keeps the (larger) heap-bounded budget: " + local);
        assertTrue(local <= Math.max(16L << 20, Runtime.getRuntime().maxMemory() / 4),
                "no decompression may ask for more than a quarter of the heap: " + local);
    }

    @Test
    void theBudgetIsAlwaysPositive() {
        // A degenerate size must not make the budget zero (zero would reject every
        // package, including an empty one, before the ratio floor applies).
        assertTrue(YsmFileCrypto.decompressionBudget(0L, true) > 0L);
        assertTrue(YsmFileCrypto.decompressionBudget(0L, false) > 0L);
        assertTrue(YsmFileCrypto.decompressionBudget(-1L, true) > 0L);
    }
}
