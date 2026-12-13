package com.ysmef.compat.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.client.model.Mesh;
import yesman.epicfight.api.client.model.MeshPart;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotVisibilityTest {
    private static MeshPart part() {
        return new MeshPart(List.of(), null, null) {
            @Override public void draw(PoseStack stack, VertexConsumer vertex, Mesh.DrawingFunction fn,
                                       int light, float r, float g, float b, float a, int overlay) {}
        };
    }

    @Test
    void interleavedSnapshotsRestoreTheirOwnMaskOnEveryDraw() {
        var store = new SnapshotVisibility();
        var hat = part();
        var wings = part();
        var other = part();
        other.setHidden(true);
        var entries = Map.of("y/Hat", hat, "y/Wings", wings, "Armor", other).entrySet();
        OpenMatrix4f[] first = {new OpenMatrix4f()};
        var second = first.clone();
        var selection = new HashSet<>(Set.of("Wings"));
        store.capture(first, selection);
        selection.clear();
        selection.add("Hat");
        store.capture(second, selection);
        for (var pose : List.of(first, second, first)) {
            hat.setHidden(false);
            wings.setHidden(false);
            assertTrue(store.restore(pose, entries));
            assertEquals(pose == second, hat.isHidden());
            assertEquals(pose == first, wings.isHidden());
            assertTrue(other.isHidden(), "leave non-YSM layers untouched");
        }
    }

    @Test
    void anAllVisibleCaptureIsDifferentFromAnUnknownOrForeignPose() {
        var store = new SnapshotVisibility();
        var hat = part();
        hat.setHidden(true);
        var entries = Map.of("y/Hat", hat).entrySet();
        var pose = new OpenMatrix4f[1];
        store.capture(pose, Set.of());
        assertFalse(store.restore(pose.clone(), entries));
        assertFalse(new SnapshotVisibility().restore(pose, entries));
        assertTrue(hat.isHidden(), "a miss must leave the mesh alone");
        assertTrue(store.restore(pose, entries));
        assertFalse(hat.isHidden());
    }
}
