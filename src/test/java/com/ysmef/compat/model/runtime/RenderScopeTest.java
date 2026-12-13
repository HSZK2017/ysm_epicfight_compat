package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderScopeTest {
    @Test
    void clearingDuringARenderRevokesOlderScopesWithoutRestoringADepartedWorld() {
        RenderScope<String> context = new RenderScope<>();
        try (var outer = context.open("old world"); var inner = context.open("old preview")) {
            context.clear();
            assertNull(context.current());
        }
        assertNull(context.current());
        try (var fresh = context.open("new world")) {
            assertEquals("new world", context.current());
        }
        assertNull(context.current());
    }

    @Test
    void cancelledRenderAndMultiplePassesHaveTheSameOuterLifetime() {
        RenderScope<Object> context = new RenderScope<>();
        Object entity = new Object();
        try (var ignored = context.open(entity)) {
            assertSame(entity, context.current()); // zero draws, e.g. PrepareModelEvent cancellation
        }
        assertNull(context.current());
        try (var ignored = context.open(entity)) {
            for (int pass = 0; pass < 3; pass++) assertSame(entity, context.current());
        }
        assertNull(context.current());
    }

    @Test
    void nestedRendererFailureRestoresTheCallerAndThenReleasesIt() {
        RenderScope<String> context = new RenderScope<>();
        try (var outer = context.open("world")) {
            assertThrows(IllegalStateException.class, () -> {
                try (var inner = context.open("preview")) {
                    assertEquals("preview", context.current());
                    throw new IllegalStateException("cancelled by addon");
                }
            });
            assertEquals("world", context.current());
        }
        assertNull(context.current());
    }
}
