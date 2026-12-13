package com.ysmef.compat.util;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ByteBudgetTest {
    @Test
    void tinyPayloadsCannotAccumulateUnboundedTaskOverhead() {
        ByteBudget budget = new ByteBudget();
        var first = budget.tryReserve(1, 1_000_000, 2);
        var second = budget.tryReserve(1, 1_000_000, 2);
        assertNotNull(first);
        assertNotNull(second);
        assertNull(budget.tryReserve(1, 1_000_000, 2));
        first.close();
        var replacement = budget.tryReserve(1, 1_000_000, 2);
        assertNotNull(replacement);
        second.close();
        replacement.close();
        assertEquals(0, budget.used());
    }

    @Test
    void liveWorkKeepsItsReservationAcrossLimitChangesAndRepeatedCleanup() {
        ByteBudget budget = new ByteBudget();
        var first = budget.tryReserve(64, 100);
        var second = budget.tryReserve(36, 100);
        assertNotNull(first);
        assertNotNull(second);
        assertNull(budget.tryReserve(1, 100));
        first.close();
        first.close();
        assertEquals(36, budget.used());
        assertNull(budget.tryReserve(1, 20));
        second.close();
        assertNotNull(budget.tryReserve(20, 20));
    }

    @Test
    void arithmeticCannotOverflowOrAdmitAnOversizeImage() {
        ByteBudget budget = new ByteBudget();
        var lease = budget.tryReserve(Long.MAX_VALUE, Long.MAX_VALUE);
        assertNotNull(lease);
        assertNull(budget.tryReserve(1, Long.MAX_VALUE));
        lease.close();
        assertNull(budget.tryReserve(-1, 100));
        assertNull(budget.tryReserve(101, 100));
    }
}
