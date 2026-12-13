package com.ysmef.compat.model.library;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelLoadRegistryTest {
    @Test
    void registrationKeepsOneOwnerThroughPrewarmAndEviction() {
        var models = new ModelLoadRegistry<Object>();
        Object accessor = new Object();
        models.begin("model", 2);
        assertThrows(IllegalStateException.class, () -> models.begin("model", 2));
        models.queued("model");
        assertTrue(models.pending("model"));
        assertNull(models.accessor("model"));
        models.ready("model", 2, accessor);
        models.cancelPending("model"); // worker finally cannot erase a completed registration
        assertSame(accessor, models.accessor("model"));
        assertFalse(models.pending("model"));
        assertEquals("model", models.pollPrewarm());
        assertNull(models.pollPrewarm());
        assertSame(accessor, models.removeAccessor("model"));
        assertTrue(models.modelIds().isEmpty());
    }

    @Test
    void replacementAndFailedLoadsCanRetryWithoutAcceptingAnOldRegistration() {
        var models = new ModelLoadRegistry<Object>();
        models.begin("model", 1);
        models.markReplaced("model");
        assertThrows(IllegalStateException.class, () -> models.ready("model", 1, new Object()));
        assertTrue(models.consumeReplacement("model"));
        models.cancelPending("model");
        models.begin("model", 2);
        assertThrows(IllegalStateException.class, () -> models.ready("model", 1, new Object()));
        models.fail("model", 1);
        assertFalse(models.failed("model"));
        models.fail("model", 2);
        models.cancelPending("model");
        assertTrue(models.failed("model"));
        models.allowRetry("model");
        models.begin("model", 2);
        models.clear();
        assertTrue(models.accessors().isEmpty());
        assertNull(models.pollPrewarm());
    }
}
