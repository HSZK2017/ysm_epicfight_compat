package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeEntityStatesTest {
    @AfterEach void clear() { RuntimeEntityStates.clearAll(); }

    @Test
    void sameUuidInAnotherEntityOrWorldCannotInheritAnOldEvaluation() {
        var states = new RuntimeEntityStates<Object>();
        UUID id = UUID.randomUUID();
        Object entity = new Object(), world = new Object();
        Object first = states.get(id, entity, world, 0, Object::new);
        assertSame(first, states.get(id, entity, world, 1, Object::new));
        Object respawn = states.get(id, new Object(), world, 2, Object::new);
        assertNotSame(first, respawn);
        assertNotSame(respawn, states.get(id, entity, new Object(), 3, Object::new));
        RuntimeEntityStates.clearAll();
        assertEquals(0, states.size());
    }

    @Test
    void unusedModelsAreSweptEvenWhenOnlyAnotherModelIsRendering() {
        var oldModel = new RuntimeEntityStates<Object>();
        var active = new RuntimeEntityStates<Object>();
        Object entity = new Object(), world = new Object();
        UUID id = UUID.randomUUID();
        oldModel.get(id, entity, world, 0, Object::new);
        active.get(id, entity, world, 61_000_000_000L, Object::new);
        assertEquals(0, oldModel.size());
        assertEquals(1, active.size());
    }
}
