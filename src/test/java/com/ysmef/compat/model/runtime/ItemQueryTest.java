package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ItemQueryTest {
    @Test
    void capturedIdentityPreservesYsmStrictAndLooseMatchingWithoutAnItemStackOrRegistry() {
        var item = new ItemQuery("example:long_sword", "example", "long_sword", false);
        assertTrue(item.matches("$example:long_sword", false));
        assertFalse(item.matches("$other:long_sword", true));
        assertTrue(item.matches(":sword", false));
        assertTrue(item.matches("example:long_sword", false));
        assertFalse(item.matches("example", false));
        assertTrue(item.matches("example", true));
        assertFalse(item.matches("empty", true));
        assertTrue(ItemQuery.EMPTY.matches(":empty", true));
        assertFalse(ItemQuery.EMPTY.matches(":empty", false));
        assertFalse(new ItemQuery(null, "", "", false).matches("example", true));
    }
}
