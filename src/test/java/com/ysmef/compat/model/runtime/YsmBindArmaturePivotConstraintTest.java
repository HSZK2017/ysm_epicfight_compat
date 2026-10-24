package com.ysmef.compat.model.runtime;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The structural pivot constraint, on a leg shaped like 艾斯卡洛's: the knee joint's only
 * directly mapped geometry is the foot, while the shin is unmapped armour.
 */
class YsmBindArmaturePivotConstraintTest {
    // bones: 0 RightLeg(thigh, mapped) 1 RightLowerLeg(mapped, no geometry) 2 RightShin(unmapped)
    //        3 RightFoot(mapped) and the same on the left, 4..7
    private static final String[] NAMES = {"RightLeg", "RightLowerLeg", "RightShin", "RightFoot",
            "LeftLeg", "LeftLowerLeg", "LeftShin", "LeftFoot"};
    private static final int[] JOINTS = {1, 2, 2, 2, 4, 5, 5, 5};
    private static final boolean[] MAPPED = {true, true, false, true, true, true, false, true};

    private static List<YsmBindArmature.BoneGeometry> parts() {
        List<YsmBindArmature.BoneGeometry> parts = new ArrayList<>();
        for (int side = 0; side < 2; side++) {
            float x = side == 0 ? 0.12F : -0.12F;
            int base = side * 4;
            parts.add(new YsmBindArmature.BoneGeometry(base, box(x, 0.50F, 1.05F)));
            parts.add(new YsmBindArmature.BoneGeometry(base + 2, box(x, 0.15F, 0.64F)));
            parts.add(new YsmBindArmature.BoneGeometry(base + 3, box(x, 0.0F, 0.23F)));
        }
        return parts;
    }

    private static List<Vector3f> box(float x, float bottom, float top) {
        List<Vector3f> out = new ArrayList<>();
        for (float y : new float[]{bottom, top}) {
            for (float dx : new float[]{-0.05F, 0.05F}) {
                for (float dz : new float[]{-0.05F, 0.05F}) {
                    out.add(new Vector3f(x + dx, y, dz));
                }
            }
        }
        return out;
    }

    private static YsmBindArmature.BindPivots pivots(Map<Integer, Vector3f> authored, List<String> warnings) {
        YsmBindArmature.GeometryInput in = new YsmBindArmature.GeometryInput(
                "synthetic", NAMES, JOINTS, MAPPED, Set.of(), parts(), authored);
        return YsmBindArmature.computePivots(in, YsmBindArmature.collectGeometry(in, m -> {}), warnings::add);
    }

    @Test
    void aKneeMeasuredAtTheAnkleTakesTheAuthorsMirroredPivot() {
        List<String> warnings = new ArrayList<>();
        YsmBindArmature.BindPivots result = pivots(Map.of(
                2, new Vector3f(0.13F, 0.58F, 0.0F), 5, new Vector3f(-0.13F, 0.58F, 0.0F)), warnings);
        assertEquals(0.58F, result.byJoint().get(2).y, 1e-5F);
        assertEquals(0.58F, result.byJoint().get(5).y, 1e-5F);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("knee")), warnings.toString());
    }

    @Test
    void withoutAUsableAuthoredPivotTheMeasurementStands() {
        float measured = pivots(Map.of(), new ArrayList<>()).byJoint().get(2).y;
        assertTrue(measured < 0.3F, "the measured knee sits at the top of the foot: " + measured);

        // A lopsided authored pair marks a bone that is not the limb's hinge: not trusted.
        float lopsided = pivots(Map.of(
                2, new Vector3f(0.13F, 0.58F, 0.0F), 5, new Vector3f(-0.13F, 0.40F, 0.0F)),
                new ArrayList<>()).byJoint().get(2).y;
        assertEquals(measured, lopsided, 1e-5F);

        // An authored pivot outside the limb's geometry (left at the origin) is not trusted either.
        float outside = pivots(Map.of(
                2, new Vector3f(0.13F, 2.0F, 0.0F), 5, new Vector3f(-0.13F, 2.0F, 0.0F)),
                new ArrayList<>()).byJoint().get(2).y;
        assertEquals(measured, outside, 1e-5F);
    }
}
