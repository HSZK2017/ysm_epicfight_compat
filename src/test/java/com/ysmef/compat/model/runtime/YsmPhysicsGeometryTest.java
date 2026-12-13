package com.ysmef.compat.model.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.model.JointTable;
import com.ysmef.compat.model.YSMMesh;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class YsmPhysicsGeometryTest {
    @Test
    void detachedColliderGeometryExcludesHiddenPartsAndInvalidVertexIndices() throws Exception {
        JsonObject runtime = JsonParser.parseString("""
                {"bones":[
                  {"name":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":7,"mapped":true},
                  {"name":"Hat","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":7,"mapped":true}
                ],"animations":{"pre_parallel_0":{"loop":1,"length":1,"bones":{
                  "Hat":{"scale":[{"t":0,"post":[0,0,0]}]}
                }}}}
                """).getAsJsonObject();
        var compile = YSMRuntimeModel.class.getDeclaredMethod("compile", String.class, JsonObject.class);
        compile.setAccessible(true);
        YSMRuntimeModel model = (YSMRuntimeModel) compile.invoke(null, "detached-geometry", runtime);
        float[] positions = {
                .1F, 0, 0, -.1F, 0, 0, 0, .1F, 0, 0, -.1F, 0, 0, 0, .1F, 0, 0, -.1F,
                10, 0, 0
        };
        String prefix = YSMMesh.BONE_PART_PREFIX;
        YsmPhysicsGeometry geometry = new YsmPhysicsGeometry(positions, List.of(
                new YsmPhysicsGeometry.Part(prefix + "Body", 0,
                        new int[]{0, 1, 2, 3, 4, 5, 0, 1, 2, 3, 4, 5, -1, Integer.MAX_VALUE}),
                new YsmPhysicsGeometry.Part(prefix + "Hat", 2,
                        new int[]{6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6})));

        YsmBodyColliders colliders = YsmBodyColliders.buildFromGeometry(geometry, model);
        assertNotNull(colliders);
        assertEquals(JointTable.TORSO, colliders.jointOf(0));
        float[] volume = colliders.resolvedVolume(0);
        assertEquals(0.0F, volume[0], 0.0001F, "the hidden hat must not pull the body collider off centre");
        assertEquals(0.1F, volume[7], 0.0001F);
    }
}
