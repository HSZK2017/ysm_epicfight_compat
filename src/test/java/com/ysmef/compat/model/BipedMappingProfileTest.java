package com.ysmef.compat.model;

import com.ysmef.compat.ysm.YSMGeoModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BipedMappingProfileTest {
    private final BipedMapping player = new BipedMapping(BipedMapping.Profile.YSM);
    private final BipedMapping maid = new BipedMapping(BipedMapping.Profile.TLM);

    @Test
    void namedVariantsDoNotChangePlayerRules() {
        YSMGeoModel.Bone bone = new YSMGeoModel.Bone();
        bone.name = "LeftArmC";
        assertEquals(BipedJoints.ROOT, player.resolveJointId(bone));
        assertEquals(BipedJoints.ARM_L, maid.resolveJointId(bone));
        assertTrue(maid.isDirectlyMapped(bone));
        assertFalse(player.isDirectlyMapped(bone));
        assertFalse(YSMJointMapper.isDirectlyMapped(bone));
        assertEquals("leftarm2", player.normalize("LeftArm2_Default"));
        assertEquals("leftarm", maid.normalize("LeftArm2_Default"));
    }

    @Test
    void geckoCoordinatesAndTextureFallbackStayFinite() {
        var model = YSMGeoModel.parse("""
                {"minecraft:geometry":[{"description":{"texture_width":0,"texture_height":-1},
                 "bones":[{"name":"leftarm","pivot":[8,12,0],"rotation":[0,20,15]}]}]}
                """);
        assertEquals(64, model.textureWidth);
        assertEquals(64, model.textureHeight);
        var bone = model.topLevelBones.get(0);
        assertEquals(-0.5F, bone.pivotX);
        assertEquals(-20, Math.toDegrees(bone.rotY), 1.0e-5);
        assertEquals(15, Math.toDegrees(bone.rotZ), 1.0e-5);
    }
}
