package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.ClothSurface;
import com.ysmef.compat.model.SkinProfile;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ClothLayersTest {
    private static final float EPS = 1e-5f;
    private static final List<List<String>> STACK = List.of(List.of("Lining"), List.of("Apron"));
    private final Vector3f[] rest = new Vector3f[8];
    private final float[] xyz = new float[14 * 3];
    private final Matrix4f frame = new Matrix4f();

    private ClothLayers.Layout prepare(boolean reverse, float apronZ, List<List<String>> order) {
        var paint = new HashMap<Integer, SkinProfile.Paint>();
        var overlays = new HashMap<Integer, SkinProfile.Overlay>();
        var parts = new ArrayList<YsmPhysicsGeometry.Part>();
        var names = List.of("A", "B", "C", "D");
        for (int i = 0; i < 8; i++) {
            int col = i % 4;
            float x = col == 0 || col == 3 ? -1 : 1;
            rest[i] = new Vector3f(reverse ? -x : x, 1 - i / 4, col < 2 ? -1 : 1);
            store(i, rest[i]);
            paint.put(i, new SkinProfile.Paint(i, new int[]{0}, new float[]{1}));
            if (i < 4) {
                int b = (i + 1) % 4;
                parts.add(new YsmPhysicsGeometry.Part("y/" + names.get(i), i, new int[]{i,b,b+4,i,b+4,i+4}));
            }
        }
        for (int j = 0; j < 2; j++) {
            String name = j == 0 ? "Lining" : "Apron";
            int start = 8 + 3 * j;
            for (int i = 0; i < 3; i++) {
                float u = i == 0 ? .2f : i == 1 ? .8f : .5f;
                float v = i == 2 ? .9f : .1f;
                store(start + i, new Vector3f((2 * u - 1) * (reverse ? -1 : 1), 1 - v, j == 0 ? -.98f : apronZ));
                overlays.put(start + i, new SkinProfile.Overlay(name, 0, u, v));
            }
            parts.add(new YsmPhysicsGeometry.Part("y/" + name, 4 + j, new int[]{start, start + 1, start + 2}));
        }
        var skin = new SkinProfile(Map.of(), paint, 4, names, .5f, overlays, order, .002f);
        return ClothLayers.prepare(skin, new YsmPhysicsGeometry(xyz, parts), rest);
    }

    private void store(int index, Vector3f p) {
        xyz[3 * index] = p.x;
        xyz[3 * index + 1] = p.y;
        xyz[3 * index + 2] = p.z;
    }

    private float z(ClothSurface surface, int index) {
        return surface.position(xyz, index, new Vector3f()).z;
    }

    @Test
    void threeLayersResolveInsideOutInEitherWindingAndDoNotMoveTheSkirt() {
        for (boolean reversed : new boolean[]{false, true}) {
            var layout = prepare(reversed, -.98f, STACK);
            var surface = new ClothSurface(layout.skin());
            var solver = new ClothLayers(layout);
            for (int draw = 0; draw < 2; draw++) {
                surface.publish(frame, rest, rest);
                assertEquals(-.98f, z(surface, 11), EPS);
                assertTrue(solver.solve(surface, name -> true, rest, frame, 1));
                assertEquals(-1, z(surface, 0), EPS);
                for (int i = 0; i < 3; i++) {
                    assertTrue(z(surface, i + 8) <= -1.002f + EPS);
                    assertTrue(z(surface, i + 11) <= z(surface, i + 8) - .002f + EPS);
                }
            }
        }
    }

    @Test
    void identicalPoseRespondsToVisibilityAndEntityChangesAndClearsOnDisable() {
        var layout = prepare(false, -.98f, STACK);
        var surface = new ClothSurface(layout.skin());
        var solver = new ClothLayers(layout);
        surface.publish(frame, rest, rest);
        assertTrue(solver.solve(surface, name -> true, rest, frame, 1));
        float separated = z(surface, 11);
        var second = new ClothSurface(layout.skin());
        second.publish(frame, rest, rest);
        assertTrue(new ClothLayers(layout).solve(second, name -> false, rest, frame, 1));
        assertEquals(-.98f, z(second, 11), EPS);
        assertEquals(separated, z(surface, 11), EPS);
        surface.publish(frame, rest, rest);
        assertTrue(solver.solve(surface, name -> !name.equals("y/Lining"), rest, frame, 1));
        assertTrue(z(surface, 11) >= separated + .0019f);
        assertTrue(z(surface, 11) <= -1.002f + EPS);
        surface.publish(frame, rest, rest);
        assertEquals(-.98f, z(surface, 11), EPS);
    }

    @Test
    void sameLayerIsNotStackedAndSeparatedFabricIsUndisturbed() {
        for (float depth : new float[]{-.98f, -1.5f}) {
            var layout = prepare(false, depth, List.of(List.of("Lining", "Apron")));
            var surface = new ClothSurface(layout.skin());
            surface.publish(frame, rest, rest);
            assertTrue(new ClothLayers(layout).solve(surface, name -> true, rest, frame, 1));
            // Adjacent panels share the same correction, even across a UV split.
            assertEquals(depth + .98f, z(surface, 11) - z(surface, 8), EPS);
        }
        var layout = prepare(false, -1.5f, STACK);
        var surface = new ClothSurface(layout.skin());
        surface.publish(frame, rest, rest);
        assertTrue(new ClothLayers(layout).solve(surface, name -> true, rest, frame, 1));
        assertEquals(-1.5f, z(surface, 11), EPS);
    }

    @Test
    void foldedHemStillClearsTheSkirtWithoutDraggingTheWholeBeltOut() {
        var layout = prepare(false, -1.5f, STACK);
        xyz[3 * 8 + 2] = xyz[3 * 9 + 2] = -1.1f;
        xyz[3 * 10 + 2] = -.4f;
        var surface = new ClothSurface(layout.skin());
        surface.publish(frame, rest, rest);
        assertTrue(new ClothLayers(layout).solve(surface, name -> true, rest, frame, 1));
        assertTrue(z(surface, 10) <= -1.002f + EPS);
        assertTrue(Math.abs(z(surface, 8) + 1.1f) < .3f);
    }

    @Test
    void mirroredAndScaledPoseInvalidatesTheSameEntityCache() {
        var layout = prepare(false, -.98f, STACK);
        var surface = new ClothSurface(layout.skin());
        var solver = new ClothLayers(layout);
        surface.publish(frame, rest, rest);
        assertTrue(solver.solve(surface, name -> true, rest, frame, 1));
        float before = z(surface, 11);
        frame.scaling(2, 2, -2);
        Vector3f[] grid = java.util.Arrays.stream(rest)
                .map(v -> frame.transformPosition(v, new Vector3f())).toArray(Vector3f[]::new);
        surface.publish(frame, rest, grid);
        assertTrue(solver.solve(surface, name -> true, grid, frame, 2));
        assertEquals(-2 * before, z(surface, 11), EPS);
    }
}
