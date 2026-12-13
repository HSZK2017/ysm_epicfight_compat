package com.ysmef.compat.model.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeCameraPublicationTest {
    private static final String ID = "test-runtime-camera-publication";

    @AfterEach
    void clear() {
        YSMRuntimeModel.setCameraTargetListener(null);
        YSMRuntimeModel.invalidate(ID);
    }

    @Test
    void revokedPreloadCannotNotifyCameraAfterReplacementPublishes() throws Exception {
        List<YSMRuntimeModel> notified = new ArrayList<>();
        YSMRuntimeModel.setCameraTargetListener(notified::add);
        Object oldJob = beginPreload();
        YSMRuntimeModel old = compileWithCamera(0.2f);
        assertNotNull(old.cameraTarget);
        assertTrue(notified.isEmpty(), "compilation alone must have no camera side effect");
        YSMRuntimeModel.invalidate(ID);

        Object newJob = beginPreload();
        YSMRuntimeModel replacement = compileWithCamera(0.7f);
        assertNotNull(replacement.cameraTarget);
        assertEquals(0.7f, replacement.cameraTarget.posU);
        finishPreload(newJob, replacement);
        finishPreload(oldJob, old);
        assertEquals(List.of(replacement), notified);
        assertSame(replacement, YSMRuntimeModel.getIfReady(ID));
        assertTrue(YSMRuntimeModel.applyIfCurrent(replacement, () -> true));
        assertFalse(YSMRuntimeModel.applyIfCurrent(old, () -> fail("an old target must not register")));
    }

    @Test
    void previouslyQueuedCameraCannotRegisterAfterItsModelLosesTheTarget() throws Exception {
        List<YSMRuntimeModel> notified = new ArrayList<>();
        YSMRuntimeModel.setCameraTargetListener(notified::add);
        Object oldJob = beginPreload();
        YSMRuntimeModel withTarget = compileWithCamera(0.2f);
        finishPreload(oldJob, withTarget);
        YSMRuntimeModel.invalidate(ID);

        Object newJob = beginPreload();
        YSMRuntimeModel withoutTarget = compile(new JsonObject());
        finishPreload(newJob, withoutTarget);
        assertEquals(List.of(withTarget, withoutTarget), notified);
        assertNull(withoutTarget.cameraTarget);
        assertFalse(YSMRuntimeModel.applyIfCurrent(withTarget, () -> fail("the revoked queued target must not register")));
    }

    private static Object beginPreload() throws Exception {
        var method = YSMRuntimeModel.class.getDeclaredMethod("beginPreload", String.class);
        method.setAccessible(true);
        Object job = method.invoke(null, ID);
        assertNotNull(job);
        return job;
    }

    private static void finishPreload(Object job, YSMRuntimeModel model) throws Exception {
        var method = YSMRuntimeModel.class.getDeclaredMethod("finishPreload", String.class, job.getClass(), YSMRuntimeModel.class);
        method.setAccessible(true);
        method.invoke(null, ID, job, model);
    }

    private static YSMRuntimeModel compileWithCamera(float u) throws Exception {
        return compile(JsonParser.parseString("""
                {"camera":{"posU":%s,"posV":0.2,"forwardU":0.4,"forwardV":0.2,"upwardU":0.3,"upwardV":0.1}}
                """.formatted(u)).getAsJsonObject());
    }

    private static YSMRuntimeModel compile(JsonObject runtime) throws Exception {
        var method = YSMRuntimeModel.class.getDeclaredMethod("compile", String.class, JsonObject.class);
        method.setAccessible(true);
        return (YSMRuntimeModel) method.invoke(null, ID, runtime);
    }
}
