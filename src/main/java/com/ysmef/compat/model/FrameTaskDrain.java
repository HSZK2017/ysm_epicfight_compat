package com.ysmef.compat.model;

import java.util.Queue;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Consumes one frame's budget. Only the next frame's caller may resume the queue. */
final class FrameTaskDrain {
    private FrameTaskDrain() {}

    static <T> void drain(Queue<T> queue, Consumer<T> action, LongSupplier clock, long budgetNanos) {
        long start = clock.getAsLong();
        T task;
        do {
            task = queue.poll();
            if (task == null) {
                return;
            }
            action.accept(task);
        } while (clock.getAsLong() - start < budgetNanos);
    }
}
