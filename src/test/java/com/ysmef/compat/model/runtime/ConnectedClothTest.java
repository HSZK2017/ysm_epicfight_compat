package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.SkinProfile;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConnectedClothTest {
    private static final int WIDTH = 8, CELLS = WIDTH * 2;
    private final Matrix4f[] deltas = new Matrix4f[CELLS];
    private final YsmPhysicsParts.Segment[] segments = new YsmPhysicsParts.Segment[CELLS];
    private final float[] xyz = new float[CELLS * 12];
    private final List<YsmPhysicsGeometry.Part> parts = new ArrayList<>();
    private final SkinProfile skin;
    private final OpenMatrix4f identity = new OpenMatrix4f(), thigh = new OpenMatrix4f();
    private final YsmMeshSecondaryMotion.PoseSource poses = new YsmMeshSecondaryMotion.PoseSource() {
        public OpenMatrix4f toOriginOf(int joint) { return identity; }
        public OpenMatrix4f poseOf(int joint) { return joint == 1 ? thigh : identity; }
    };

    ConnectedClothTest() {
        List<String> names = new ArrayList<>();
        Map<Integer, SkinProfile.Paint> paint = new HashMap<>();
        for (int i = 0; i < CELLS; i++) {
            String name = "panel" + i;
            names.add(name);
            deltas[i] = new Matrix4f();
            segments[i] = new YsmPhysicsParts.Segment(i, name, 7, new Vector3f(), new Vector3f(0, -1, 0),
                    1, .1f, 1, 1, 1, 1, -1, new int[]{i}, false, new int[0]);
            int base = 4 * i;
            parts.add(new YsmPhysicsGeometry.Part("y/" + name, i,
                    new int[]{base, base + 1, base + 2, base + 2, base + 3, base}));
            int next = (i % WIDTH == WIDTH - 1) ? i - WIDTH + 1 : i + 1;
            int k = base;
            for (int node : new int[]{i, next, next + WIDTH, i + WIDTH}) {
                double angle = node % WIDTH * 2 * Math.PI / WIDTH;
                xyz[3 * k] = (float) Math.sin(angle);
                xyz[3 * k + 1] = 2 - node / WIDTH;
                xyz[3 * k + 2] = (float) Math.cos(angle);
                paint.put(k++, new SkinProfile.Paint(node, new int[]{7, 1}, new float[]{.75f, .25f}));
            }
        }
        skin = new SkinProfile(Map.of(), paint, WIDTH, names, .8f);
    }

    private ConnectedCloth.Pattern pattern() {
        return ConnectedCloth.prepare(skin, new YsmPhysicsGeometry(xyz, parts), segments, new boolean[CELLS]);
    }

    @Test
    void crossingTheThighAxisKeepsTheOriginalSideWithoutAnUnboundedKick() {
        // A front and back edge have each travelled through the thigh to the other side.
        float push = ConnectedCloth.edgeContact(0, .15f, -.2f, .1f, 1);
        assertEquals(.02f, push, 1e-6f);
        assertEquals(-push, ConnectedCloth.edgeContact(0, -.15f, .2f, .1f, 1), 1e-6f);
        assertEquals(2 * push, ConnectedCloth.edgeContact(0, .15f, -.4f, .1f, 2), 1e-6f);
        // At rest there may already be less space than the capsule radius.
        assertEquals(0, ConnectedCloth.edgeContact(0, .07f, .07f, .1f, 1));
        assertEquals(0, ConnectedCloth.edgeContact(0, -.15f, -.2f, .1f, 1));
        assertEquals(0, ConnectedCloth.edgeContact(.2f, .15f, -.2f, .1f, 1));
        assertEquals(0, ConnectedCloth.edgeContact(0, .01f, -.2f, .1f, 1));
    }

    @Test
    void anImpulseReachesBothNeighboursAcrossTheWrapAndTheNextRow() {
        var cloth = new ConnectedCloth(pattern());
        deltas[0].translation(.3f, 0, .4f);
        var surface = cloth.project(poses, deltas, null);
        assertNotNull(surface);
        Vector3f[] moved = new Vector3f[WIDTH * 3];
        for (int v = 0; v < xyz.length / 3; v++) {
            int node = skin.vertices().get(v).node();
            var shift = surface.position(xyz, v, new Vector3f()).sub(xyz[3*v], xyz[3*v+1], xyz[3*v+2]);
            if (moved[node] != null) assertEquals(0, moved[node].distance(shift), 1e-6f);
            moved[node] = shift;
        }
        for (int i = 0; i < WIDTH; i++) assertEquals(0, moved[i].length(), 1e-6f);
        assertTrue(moved[WIDTH + 2].length() > 1e-4f);
        assertTrue(moved[2 * WIDTH - 1].length() > 1e-4f);
        assertTrue(moved[2 * WIDTH].length() > 1e-4f);
        assertTrue(moved[WIDTH].distance(moved[WIDTH + 3]) > 1e-4f);
    }

    @Test
    void weightedPoseAndHeldLodAreIndependentPerEntity() {
        var shared = pattern();
        var first = new ConnectedCloth(shared);
        var second = new ConnectedCloth(shared);
        var atRest = first.project(poses, deltas, null);
        thigh.m30 = .4f;
        var moved = second.project(poses, deltas, null);
        for (int i = 0; i < xyz.length / 3; i++) {
            assertEquals(0, atRest.position(xyz, i, new Vector3f()).distance(xyz[3*i],xyz[3*i+1],xyz[3*i+2]), 1e-5f);
            assertEquals(.1f, moved.position(xyz, i, new Vector3f()).x - xyz[3*i], 1e-5f);
        }
        assertEquals(.1f, first.project(poses, deltas, null).position(xyz, 0, new Vector3f()).x, 1e-5f);
        thigh.m32 = Float.NaN;
        assertNull(first.project(poses, deltas, null));
    }

    @Test
    void missingOrHeldPanelCannotSilentlyOpenTheRing() {
        boolean[] held = new boolean[CELLS];
        held[3] = true;
        var geometry = new YsmPhysicsGeometry(xyz, parts);
        assertThrows(IllegalArgumentException.class, () -> ConnectedCloth.prepare(skin, geometry, segments, held));
        var truncated = Arrays.copyOf(segments, CELLS - 1);
        assertThrows(IllegalArgumentException.class, () ->
                ConnectedCloth.prepare(skin, geometry, truncated, new boolean[CELLS]));
    }
}
