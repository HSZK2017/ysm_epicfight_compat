package com.ysmef.compat.model;

import org.junit.jupiter.api.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class FrameTaskDrainTest {
    @Test
    void overBudgetUploadLeavesWorkUntilTheNextFrame() {
        var queue = new ArrayDeque<>(List.of(1, 2, 3));
        var done = new ArrayList<Integer>();
        var clock = new AtomicLong();
        java.util.function.Consumer<Integer> upload = value -> {
            done.add(value);
            clock.addAndGet(11);
        };
        FrameTaskDrain.drain(queue, upload, clock::get, 10);
        assertEquals(List.of(1), done);
        assertEquals(List.of(2, 3), List.copyOf(queue));
        FrameTaskDrain.drain(queue, upload, clock::get, 10);
        assertEquals(List.of(1, 2), done);
        FrameTaskDrain.drain(queue, upload, clock::get, 10);
        assertEquals(List.of(1, 2, 3), done);
        assertTrue(queue.isEmpty());
    }

    @Test
    void cheapWorkSharesOneBudgetIncludingDiscardedTasks() {
        var queue = new ArrayDeque<>(List.of(1, 2, 3, 4));
        var clock = new AtomicLong();
        FrameTaskDrain.drain(queue, value -> clock.addAndGet(5), clock::get, 10);
        assertEquals(List.of(3, 4), List.copyOf(queue));
    }

    @Test
    void emptyQueueDoesNotInvokeUploader() {
        FrameTaskDrain.drain(new ArrayDeque<>(), value -> fail("no task"), () -> 0L, 10);
    }
}
