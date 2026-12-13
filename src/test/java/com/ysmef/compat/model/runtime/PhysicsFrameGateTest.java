package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhysicsFrameGateTest {
    @Test
    void overlayAndCapturePassesDoNotAdvanceTheSimulationOrItsLodParity() {
        PhysicsFrameGate gate = new PhysicsFrameGate();
        assertFalse(gate.advance(10, AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME));
        assertFalse(gate.advance(10, AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME));
        assertTrue(gate.advance(11, AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME));
        assertFalse(gate.advance(11, AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME));
        assertEquals(2, gate.frames());
        assertFalse(gate.advance(12, AnimatorLod.PhysicsCadence.FROZEN));
        assertTrue(gate.advance(13, AnimatorLod.PhysicsCadence.EVERY_FRAME));
        assertFalse(gate.advance(13, AnimatorLod.PhysicsCadence.EVERY_FRAME));
    }
}
