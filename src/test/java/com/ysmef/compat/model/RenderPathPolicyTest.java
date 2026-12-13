package com.ysmef.compat.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderPathPolicyTest {
    @Test
    void customMaterialOutlineAndCameraCaptureKeepTheirOriginalShaderAndBufferSemantics() {
        assertEquals(RenderPathPolicy.Pass.CAPTURE, RenderPathPolicy.classify("entity_cutout", true, false));
        assertEquals(RenderPathPolicy.Pass.OUTLINE, RenderPathPolicy.classify("entity_cutout", false, true));
        assertEquals(RenderPathPolicy.Pass.CUSTOM, RenderPathPolicy.classify("addon_glowing_overlay", false, false));
        assertEquals(RenderPathPolicy.Pass.MATERIAL, RenderPathPolicy.classify("entity_translucent", false, false));
        for (var pass : RenderPathPolicy.Pass.values()) {
            assertEquals(pass == RenderPathPolicy.Pass.MATERIAL, RenderPathPolicy.directMaterial(pass, true));
            assertFalse(RenderPathPolicy.directMaterial(pass, false));
        }
        assertTrue(RenderPathPolicy.preferCpu(true, 100_000, 10_000));
        assertFalse(RenderPathPolicy.preferCpu(false, 100_000, 10_000));
        assertTrue(RenderPathPolicy.preferCpu(false, 10_000, 10_000));
    }
}
