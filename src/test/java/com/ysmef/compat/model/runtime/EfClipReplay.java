package com.ysmef.compat.model.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.model.JointTable;
import net.minecraft.resources.ResourceLocation;
import yesman.epicfight.api.animation.AnimationClip;
import yesman.epicfight.api.asset.JsonAssetLoader;
import yesman.epicfight.api.utils.math.OpenMatrix4f;
import yesman.epicfight.model.armature.HumanoidArmature;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Decode on BIPED, then hand the resulting Pose to the rebound armature as YSMRuntimeBridge does.
 * This replays an isolated clip, without the live animator's layers or movement speed adjustment. */
final class EfClipReplay implements YsmMeshSecondaryMotion.PoseSource {
    private final HumanoidArmature target;
    private final AnimationClip clip;
    final String path;
    final boolean loop;

    static HumanoidArmature biped() throws IOException {
        try (InputStream stream = EfClipReplay.class.getResourceAsStream("/epicfight/biped.json")) {
            assertNotNull(stream);
            var doc = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            var id = ResourceLocation.fromNamespaceAndPath("epicfight", "animmodels/entity/biped.json");
            return new JsonAssetLoader(doc.getAsJsonObject(), id).loadArmature(HumanoidArmature::new);
        }
    }

    EfClipReplay(JsonObject doc, HumanoidArmature target, String path, boolean loop) throws IOException {
        this.path = path;
        this.target = target;
        this.loop = loop;
        var nodes = doc.getAsJsonArray("animation");
        assertEquals("Root", nodes.get(0).getAsJsonObject().get("name").getAsString(), path);
        for (var node : nodes) {
            String name = node.getAsJsonObject().get("name").getAsString();
            int id = JointTable.idOf(name);
            assertTrue(id >= 0, name);
            assertEquals(id, target.searchJointByName(name).getId(), name);
        }
        clip = new JsonAssetLoader(doc, null).loadAnimationClip(biped());
        assertEquals(nodes.size(), joints(), path);
        assertTrue(duration() > 0 && Float.isFinite(duration()), path);
        clip.bakeKeyframes();
    }

    int joints() { return clip.getJointTransforms().size(); }
    float duration() { return clip.getClipTime(); }

    int frames(int loopFrames, float step) {
        return loop ? loopFrames : 1 + (int) Math.ceil(duration() / step);
    }

    void at(float seconds) {
        float t = loop ? seconds % duration() : Math.min(seconds, duration());
        target.setPose(clip.getPoseInTime(t));
    }

    @Override public OpenMatrix4f toOriginOf(int joint) {
        return target.searchJointById(joint).getToOrigin();
    }

    @Override public OpenMatrix4f poseOf(int joint) {
        return target.getPoseMatrices()[joint];
    }
}
