package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeLookupTest {
    @Test
    void lookupDoesNotLoadAndInvalidationRevokesAnUnstartedCompile() {
        String id = "test-no-synchronous-runtime-lookup";
        List<Runnable> queued = new ArrayList<>();
        YSMRuntimeModel.invalidate(id);
        assertNull(YSMRuntimeModel.getIfReady(id));
        assertTrue(queued.isEmpty());
        YSMRuntimeModel.preloadAsync(id, queued::add);
        YSMRuntimeModel.preloadAsync(id, queued::add);
        assertEquals(1, queued.size());
        assertNull(YSMRuntimeModel.getIfReady(id));
        YSMRuntimeModel.invalidate(id);
        queued.get(0).run(); // revoked before any I/O or publication
        assertNull(YSMRuntimeModel.getIfReady(id));
        YSMRuntimeModel.preloadAsync(id, queued::add);
        assertEquals(2, queued.size());
        YSMRuntimeModel.invalidate(id);
    }
}
