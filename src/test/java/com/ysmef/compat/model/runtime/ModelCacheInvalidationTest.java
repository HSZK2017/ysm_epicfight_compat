package com.ysmef.compat.model.runtime;

import com.google.gson.JsonObject;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.animation.Joint;
import yesman.epicfight.api.animation.Pose;
import yesman.epicfight.api.utils.math.OpenMatrix4f;
import yesman.epicfight.model.armature.HumanoidArmature;
import java.lang.reflect.Field;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ModelCacheInvalidationTest {
    @AfterEach
    void clear() { YSMRuntimeModel.invalidateAll(); }

    @Test
    void runtimeEvictionAlsoReleasesBindRuntimeFistsAndPose() throws Exception {
        HumanoidArmature evicted = seed("evicted");
        HumanoidArmature retained = seed("retained");
        YSMRuntimeModel.invalidate("evicted");
        YSMRuntimeModel.invalidate("evicted"); // idempotent
        assertFalse(cache(YSMRuntimeModel.class, "CACHE").containsKey("evicted"));
        assertFalse(cache(YsmBindArmature.class, "BY_MODEL").containsKey("evicted"));
        assertFalse(cache(YsmBindArmature.class, "FIST_BY_MODEL").containsKey("evicted"));
        assertFalse(cache(YsmBindArmature.class, "POSES").containsKey(evicted));
        assertSame(retained, YsmBindArmature.getBuiltArmature("retained"));
        assertTrue(cache(YSMRuntimeModel.class, "CACHE").containsKey("retained"));
        assertTrue(cache(YsmBindArmature.class, "FIST_BY_MODEL").containsKey("retained"));
        assertTrue(cache(YsmBindArmature.class, "POSES").containsKey(retained));
    }

    @Test
    void fullRuntimeInvalidationReleasesAllDependentCaches() throws Exception {
        seed("a");
        seed("b");
        YSMRuntimeModel.invalidateAll();
        assertTrue(cache(YSMRuntimeModel.class, "CACHE").isEmpty());
        for (String name : new String[]{"BY_MODEL", "FIST_BY_MODEL", "POSES"}) {
            assertTrue(cache(YsmBindArmature.class, name).isEmpty(), name);
        }
    }

    private static HumanoidArmature seed(String id) throws Exception {
        var compile = YSMRuntimeModel.class.getDeclaredMethod("compile", String.class, JsonObject.class);
        compile.setAccessible(true);
        Object runtime = compile.invoke(null, id, new JsonObject());
        Joint root = new Joint("Root", 0, new OpenMatrix4f());
        HumanoidArmature armature = new HumanoidArmature(id, 1, root, Map.of("Root", root));
        Class<?> entryType = Class.forName(YsmBindArmature.class.getName() + "$Entry");
        var constructor = entryType.getDeclaredConstructor(YSMRuntimeModel.class, HumanoidArmature.class);
        constructor.setAccessible(true);
        cache(YSMRuntimeModel.class, "CACHE").put(id, runtime);
        cache(YsmBindArmature.class, "BY_MODEL").put(id, constructor.newInstance(runtime, armature));
        cache(YsmBindArmature.class, "FIST_BY_MODEL").put(id, new Vector3f[]{new Vector3f()});
        cache(YsmBindArmature.class, "POSES").put(armature, new Pose());
        return armature;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> cache(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<Object, Object>) field.get(null);
    }
}
