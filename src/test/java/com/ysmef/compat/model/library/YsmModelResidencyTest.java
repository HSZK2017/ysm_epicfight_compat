package com.ysmef.compat.model.library;

import com.ysmef.compat.model.library.YsmModelResidency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YsmModelResidencyTest {
    @Test
    void memoryBudgetEvictsLruEvenBelowTheModelCountLimitAndKeepsOneLargeActiveModel() {
        YsmModelResidency residency = new YsmModelResidency();
        residency.touch("small");
        residency.estimateBaseBytes("small", 20);
        residency.touch("large");
        residency.estimateBaseBytes("large", 100);
        assertEquals("small", residency.claimEviction(64, 80, ignored -> 10L, ignored -> false));
        assertEquals(110, residency.estimatedBytes(ignored -> 10L));
        assertNull(residency.claimEviction(64, 80, ignored -> 10L, ignored -> false));
        residency.clear();
        assertEquals(0, residency.estimatedBytes(ignored -> 10L));
    }

    @Test
    void evictsTheOldestModelThatWasNotUsedAgain() {
        YsmModelResidency residency = new YsmModelResidency();
        residency.touch("first");
        residency.touch("second");
        residency.touch("third");
        residency.touch("first");

        assertEquals("second", residency.claimEviction(2, ignored -> false));
        assertEquals(2, residency.trackedCount());
        assertNull(residency.claimEviction(2, ignored -> false));
    }

    @Test
    void protectedModelStaysTrackedForLaterTrim() {
        YsmModelResidency residency = new YsmModelResidency();
        residency.touch("pending");
        residency.touch("middle");
        residency.touch("newest");

        assertEquals("middle", residency.claimEviction(1, "pending"::equals));
        assertEquals("newest", residency.claimEviction(1, "pending"::equals));
        assertNull(residency.claimEviction(1, "pending"::equals));
        assertEquals(1, residency.trackedCount());
        residency.touch("later");
        assertEquals("pending", residency.claimEviction(1, ignored -> false));
    }

    @Test
    void instantiatedMeshTrackingHasTheSameInvalidationBoundary() {
        YsmModelResidency residency = new YsmModelResidency();
        residency.markLoaded("model");
        assertTrue(residency.isLoaded("model"));
        assertEquals(1, residency.trackedCount());
        assertTrue(residency.forgetLoaded("model"));
        assertFalse(residency.isLoaded("model"));

        residency.markLoaded("model");
        residency.clear();
        assertFalse(residency.isLoaded("model"));
        assertEquals(0, residency.trackedCount());
    }
}
