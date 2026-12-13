package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the AUTO safety backstop of {@code secondaryMotionMaxChains}.
 *
 * <p>The default ({@code -1}, AUTO) means "the model's classification decides", and real
 * models land between 4 and 60 simulated bones - that meaning is deliberately unchanged.
 * What this pins is that AUTO is not a licence for unbounded per-frame work when the model
 * package came from a server: the selection is clamped to the same 512 the config key's own
 * range ends at, which is far above real models, so ordinary models are not affected.
 */
class YsmPhysicsPartsAutoCapTest {

    @Test
    void automaticCapBecomesTheDocumentedSafetyCeiling() {
        assertEquals(YsmPhysicsParts.AUTO_SAFETY_MAX_CHAINS,
                YsmPhysicsParts.safetyCappedChains(YsmPhysicsTuning.AUTO),
                "AUTO must be clamped to the safety ceiling");
        assertEquals(512, YsmPhysicsParts.AUTO_SAFETY_MAX_CHAINS,
                "the safety ceiling is the config key's own upper bound");
    }

    @Test
    void configuredCapsAreNotAltered() {
        assertEquals(5, YsmPhysicsParts.safetyCappedChains(5));
        assertEquals(96, YsmPhysicsParts.safetyCappedChains(96));
        assertEquals(YsmPhysicsParts.AUTO_SAFETY_MAX_CHAINS,
                YsmPhysicsParts.safetyCappedChains(YsmPhysicsParts.AUTO_SAFETY_MAX_CHAINS),
                "a cap at the ceiling stays at the ceiling");
        assertEquals(0, YsmPhysicsParts.safetyCappedChains(0),
                "0 still means 'secondary motion disabled', not the safety ceiling");
    }

    @Test
    void theRealModelRangeIsFarBelowTheCeiling() {
        // The comment on the config key says real models land between 4 and 60 bones; the
        // clamp must never be what limits one of them.
        for (int realModelBones : new int[]{4, 22, 40, 59, 60}) {
            assertEquals(realModelBones, YsmPhysicsParts.safetyCappedChains(realModelBones),
                    realModelBones + " bones is a real model and must not be clamped");
        }
    }
}
