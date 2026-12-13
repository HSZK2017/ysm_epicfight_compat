package com.ysmef.compat.model.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.model.JointTable;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EfClipReplayTest {
    private static JsonObject resource(String name) throws Exception {
        try (var stream = EfClipReplayTest.class.getResourceAsStream("/epicfight/" + name + ".json")) {
            assertNotNull(stream);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void interpolatesInMinecraftSpaceInsteadOfHoldingThePreviousKey() throws Exception {
        var reference = EfClipReplay.biped();
        assertEquals(0.763972f, reference.rootJoint.getLocalTransform().m31, 1e-5f);
        var walk = new EfClipReplay(resource("anim_walk"), reference, "walk", true);
        // Raw Blender Z values at 0 and 0.1167 s, independent of the EF sampler.
        float half = (0.777496f + 0.685790f) / 2;
        walk.at(0.1167f / 2);
        assertEquals(half, walk.poseOf(JointTable.ROOT).m31, 1e-5f);
        walk.at(walk.duration() + 0.1167f / 2);
        assertEquals(half, walk.poseOf(JointTable.ROOT).m31, 1e-5f);
    }

    @Test
    void samplesTheEndOfANonLoopingClipOnce() throws Exception {
        var jump = new EfClipReplay(resource("anim_jump"), EfClipReplay.biped(), "jump", false);
        assertEquals(21, jump.frames(600, 1f / 60));
        jump.at(0);
        float start = jump.poseOf(0).m31;
        jump.at(jump.duration());
        float end = jump.poseOf(0).m31;
        assertTrue(Math.abs(start - end) > 0.01f);
        jump.at(jump.duration() + 0.05f);
        assertEquals(end, jump.poseOf(0).m31, 1e-6f);
    }

    @Test
    void respectsPretriangulatedIndicesAndKeepsTheLastTriangle() {
        JsonObject mesh = JsonParser.parseString("""
                {"vertices":{"positions":{"array":[0,0,0, 1,0,0, 1,0,1, 0,0,1]},
                  "parts":{"p":{"array":[0,9,8, 1,9,8, 2,9,8, 2,9,8, 3,9,8, 0,9,8]}}}}
                """).getAsJsonObject();
        var part = YsmLegSkirtCollisionProbeTest.Rig.meshGeometry(mesh, "p");
        assertEquals(2, part.triangles.size());
        assertArrayEquals(new int[]{3, 4, 5}, part.triangles.get(1));
        assertEquals(1f, part.corners.get(4).y);
        assertEquals(0f, part.corners.get(5).x);
    }

    @Test
    void aCloserInteriorCannotBePrunedByAnEarlierPointNearACorner() {
        var leg = List.of(new Vector3f(), new Vector3f(1, 0, 0), new Vector3f(0, 1, 0));
        var panel = List.of(new Vector3f(0, 0, 0.1f), new Vector3f(0.3f, 0.3f, 0.01f));
        assertEquals(0.01, YsmSkirtRebindProbeTest.minFaceDistance(panel, leg,
                List.of(new int[]{0, 1, 2}), 1.415f), 1e-6);
    }

    @Test
    void partMotionPrecedesBothSkinningTransforms() {
        var delta = new OpenMatrix4f().translate(1, 0, 0);
        var leg = new OpenMatrix4f();
        leg.m00 = leg.m11 = 0;
        leg.m01 = 1;
        leg.m10 = -1;
        var v = YsmSkirtRebindProbeTest.place(new Vector3f(), delta, new OpenMatrix4f(), leg, 0.25f);
        assertEquals(0.75f, v.x, 1e-6f);
        assertEquals(0.25f, v.y, 1e-6f);
    }
}
