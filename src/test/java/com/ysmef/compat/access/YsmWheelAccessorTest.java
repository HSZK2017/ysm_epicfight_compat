package com.ysmef.compat.access;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class YsmWheelAccessorTest {
    public static class OpenAnimatable {
        public String getSelectedModelId() { return "wave"; }
        public boolean isModelSwitching() { return true; }
    }
    public static class RelocatedAnimatable {
        public String getModelId() { return "dance"; }
        public boolean isModelSwitching() { return false; }
    }
    public static class IncompleteAnimatable {
        public String getSelectedModelId() { return "unavailable"; }
    }

    @AfterEach void clear() { YsmWheelAnimationState.invalidate(); }

    @Test
    void featureMethodsAreResolvedPerConcreteClassAndMissingFeaturesDoNotPoisonOthers() {
        assertEquals(YsmWheelAnimationState.State.NONE, YsmWheelAnimationState.readAnimatable(new IncompleteAnimatable()));
        assertEquals(new YsmWheelAnimationState.State("wave", true),
                YsmWheelAnimationState.readAnimatable(new OpenAnimatable()));
        assertEquals(new YsmWheelAnimationState.State("dance", false),
                YsmWheelAnimationState.readAnimatable(new RelocatedAnimatable()));
        assertEquals(new YsmWheelAnimationState.State("wave", true),
                YsmWheelAnimationState.readAnimatable(new OpenAnimatable()));
    }
}
