package com.ysmef.compat.ysm;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class YsmDiscoveryTest {
    @Test
    void moduleListingCanDiscoverARelocatedHolderWithoutForgeScanData() {
        String provider = "com.elfmcys.yesstevemodel.forge.relocated.Provider";
        var listed = List.of(YsmClasses.CAPABILITY_CLASS, provider);
        var holder = YsmClasses.findPlayerCapabilityHolder(listed,
                name -> name.equals(provider) ? new YsmClasses.Holder(name, "PLAYER_CAP") : null);
        assertNotNull(holder);
        assertEquals(YsmFork.Fork.MODERN_YSM, YsmFork.identifyDiscovered("test", listed, holder).fork());
    }

    @Test
    void failedReflectionIsUnknownRatherThanEvidenceOfObfuscation() {
        assertNull(YsmFork.identifyDiscovered("test", List.of(YsmClasses.CAPABILITY_CLASS), null));
        assertNull(YsmFork.identifyDiscovered("test", List.of("com.elfmcys.yesstevemodel.mixin.Readable"), null));
        assertNull(YsmFork.identifyDiscovered("test", List.of(), null));
    }
}
