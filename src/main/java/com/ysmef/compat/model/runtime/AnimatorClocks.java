package com.ysmef.compat.model.runtime;

/**
 * Clock-domain rules for the per-player animator state, kept pure so they can be
 * tested without a running game.
 *
 * <p>Two clocks are involved here, and they are not interchangeable:
 *
 * <ul>
 *   <li>the <b>animation clock</b> is an entity's own tick counter plus the frame's
 *       partial tick. It restarts at 0 on respawn and on a dimension change while the
 *       animator itself survives (it is keyed by UUID), so a <i>backwards</i> counter
 *       means the recorded animation phases belong to another life or world. Left
 *       alone, {@code anim_time = now - animStart} becomes negative, clamps to 0 and
 *       the animation freezes until the new counter catches up with the previous
 *       session's length;</li>
 *   <li>the <b>liveness clock</b> is only used to evict animators nobody rendered for
 *       a while. It has to be monotonic, so it must not be a level's game time: a new
 *       world starts lower, which would stall the sweep (or, with a plain subtraction,
 *       make every old stamp look fresh forever). {@link System#nanoTime()} is used
 *       instead.</li>
 * </ul>
 */
final class AnimatorClocks {

    private AnimatorClocks() {}

    /** "No previous observation": an entity's first tick is not a restart. */
    static final int UNSET_TICK = Integer.MIN_VALUE;

    /**
     * "Never swept": a monotonic clock has no meaningful zero and {@link System#nanoTime()}
     * may itself be negative, so a reachable value like {@code -1} must not be the sentinel.
     */
    static final long UNSET_NANOS = Long.MIN_VALUE;

    /** Whether an entity tick counter restarted (respawn / dimension change). */
    static boolean restarted(int previousTick, int currentTick) {
        return previousTick != UNSET_TICK && currentTick < previousTick;
    }

    /** Whether the periodic sweep is due on the monotonic liveness clock. */
    static boolean sweepDue(long lastSweepAt, long now, long intervalNanos) {
        return lastSweepAt == UNSET_NANOS || now - lastSweepAt >= intervalNanos;
    }

    /**
     * Whether an animator stamped at {@code lastUsedAt} is stale on the monotonic
     * liveness clock. A stamp "from the future" is not stale: it means the clock source
     * changed, the stamp is rewritten on the next frame, and evicting on a negative
     * interval would kill animators that are being rendered.
     */
    static boolean isStale(long now, long lastUsedAt, long ttlNanos) {
        return now - lastUsedAt > ttlNanos;
    }
}
