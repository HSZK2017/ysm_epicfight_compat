package com.ysmef.compat.model.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the clock-domain rules the per-player animator depends on (see
 * {@link AnimatorClocks} for why the two clocks must not be confused).
 *
 * <p>Regression for the audit findings "animation phases survive a respawn/dimension
 * change and freeze" and "the liveness sweep uses the level's game time, so a new
 * world moves it backwards and the sweep stops".
 */
class AnimatorClocksTest {

    @Test
    void theFirstObservedTickIsNotARestart() {
        assertFalse(AnimatorClocks.restarted(AnimatorClocks.UNSET_TICK, 0));
        assertFalse(AnimatorClocks.restarted(AnimatorClocks.UNSET_TICK, 72000));
    }

    @Test
    void aBackwardsEntityTickMeansRespawnOrDimensionChange() {
        assertTrue(AnimatorClocks.restarted(72000, 0),
                "a respawn/dimension change restarts tickCount at 0; the animator must be told");
        assertTrue(AnimatorClocks.restarted(5, 4));
        assertFalse(AnimatorClocks.restarted(5, 5));
        assertFalse(AnimatorClocks.restarted(5, 6));
    }

    @Test
    void theSweepRunsOnItsIntervalWithoutStalling() {
        assertTrue(AnimatorClocks.sweepDue(AnimatorClocks.UNSET_NANOS, 0L, 300L),
                "the first call must schedule a sweep");
        // nanoTime has no meaningful zero and may be negative; the sentinel must not be a
        // reachable value, or the sweep would run every frame on a VM whose clock is negative.
        assertTrue(AnimatorClocks.sweepDue(AnimatorClocks.UNSET_NANOS, -5_000L, 300L));
        assertFalse(AnimatorClocks.sweepDue(100L, 399L, 300L));
        assertTrue(AnimatorClocks.sweepDue(100L, 400L, 300L));
        // A monotonic clock cannot go backwards; the same subtraction stays valid across
        // worlds (this is why the liveness clock is not the level's game time).
        assertFalse(AnimatorClocks.sweepDue(1_000L, 1_100L, 300L));
        assertTrue(AnimatorClocks.sweepDue(1_000L, 2_000L, 300L));
    }

    @Test
    void aStampFromTheFutureIsNotStale() {
        assertFalse(AnimatorClocks.isStale(5L, 4000L, 1200L),
                "a stamp ahead of the clock means the clock source changed, not that the animator is unused");
        assertFalse(AnimatorClocks.isStale(1200L, 0L, 1200L), "exactly the TTL is not yet stale");
        assertTrue(AnimatorClocks.isStale(1201L, 0L, 1200L));
    }
}
