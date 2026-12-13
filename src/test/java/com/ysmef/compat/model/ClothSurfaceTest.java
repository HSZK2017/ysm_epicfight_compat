package com.ysmef.compat.model;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClothSurfaceTest {
    @Test
    void anOverlayFollowsAllFourCornersAcrossTheWrapAndRetainsItsRestOffset() {
        var skin = new SkinProfile(Map.of(), Map.of(), 3, List.of("A", "B", "C"), .6f,
                Map.of(0, new SkinProfile.Overlay("Apron", 2, .25f, .5f)));
        var surface = new ClothSurface(skin);
        var root = new Matrix4f().translation(1, 2, 3);
        float[] xyz = {0, 0, -.04f};
        var rest = new Vector3f[6];
        var solved = new Vector3f[6];
        for (int i = 0; i < rest.length; i++) {
            rest[i] = new Vector3f(i, 0, i);
            solved[i] = root.transformPosition(rest[i], new Vector3f());
        }
        surface.publish(root, rest, solved);
        assertEquals(List.of("A", "B", "C", "Apron"), surface.panels());
        assertEquals(0, surface.position(xyz, 0, new Vector3f()).distance(1, 2, 2.96f), 1e-6f);
        solved[2].x += 1;
        solved[0].y += 2;
        solved[5].z += 3;
        solved[3].z += 4;
        surface.publish(root, rest, solved);
        assertEquals(0, surface.position(xyz, 0, new Vector3f())
                .distance(1.375f, 2.25f, 2.96f + 1.625f), 1e-6f);
    }
}
