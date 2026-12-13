package com.ysmef.compat.model.runtime;

import com.ysmef.compat.animation.EvaluationRateLimiter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the distance-LOD rules of the runtime: which Hz a distance deserves, how that combines
 * with the user's cap, and how the physics cadence follows the same bands.
 *
 * <p>The report that motivated this class (F5) was not "the wrong threshold" but "the wrong
 * unit": the old distance gate was {@code tick % 2 / % 6} checked once per render frame, so the
 * achieved rate was 30/10 Hz only at 60 FPS and scaled up with the frame rate (72/24 Hz at
 * 144 FPS, 120/40 Hz at 240 FPS). The rate is now enforced through
 * {@link EvaluationRateLimiter}; these tests measure the achieved rate over simulated render
 * loops, so a regression to frame-rate-dependent throttling fails here even if the band
 * arithmetic still "looks" right.
 */
class AnimatorLodTest {

    private static final double NEAR_SQUARED = AnimatorLod.NEAR_DISTANCE * AnimatorLod.NEAR_DISTANCE;
    private static final double FAR_SQUARED = AnimatorLod.FAR_DISTANCE * AnimatorLod.FAR_DISTANCE;

    @Test
    void nearAndBoundaryDistancesAreUnlimited() {
        assertEquals(0, AnimatorLod.targetHz(0.0), "standing on the camera is not throttled");
        assertEquals(0, AnimatorLod.targetHz(30.0 * 30.0));
        assertEquals(0, AnimatorLod.targetHz(NEAR_SQUARED),
                "exactly 40 blocks stays unlimited, matching the old strict > comparison");
    }

    @Test
    void middleBandIsThirtyHertzAndFarBandIsTen() {
        assertEquals(AnimatorLod.MID_HZ, AnimatorLod.targetHz(NEAR_SQUARED + 1.0),
                "just past 40 blocks is the middle band");
        assertEquals(AnimatorLod.MID_HZ, AnimatorLod.targetHz(FAR_SQUARED),
                "exactly 64 blocks is still the middle band");
        assertEquals(AnimatorLod.FAR_HZ, AnimatorLod.targetHz(FAR_SQUARED + 1.0));
        assertEquals(AnimatorLod.FAR_HZ, AnimatorLod.targetHz(256.0 * 256.0));
    }

    /**
     * A degenerate distance (NaN from a mid-teleport bounding box) must not be read as
     * "infinitely far": freezing the animation of an entity next to the camera is visible,
     * evaluating one extra frame is not.
     */
    @Test
    void nonFiniteDistanceIsTreatedAsNear() {
        assertEquals(0, AnimatorLod.targetHz(Double.NaN));
        assertEquals(AnimatorLod.FAR_HZ, AnimatorLod.targetHz(Double.POSITIVE_INFINITY));
    }

    @Test
    void effectiveRateIsTheStricterOfDistanceAndCap() {
        assertEquals(0, AnimatorLod.effectiveHz(0, 0), "no LOD and no cap means every frame");
        assertEquals(60, AnimatorLod.effectiveHz(0, 60), "the cap alone bounds near players");
        assertEquals(30, AnimatorLod.effectiveHz(30, 0), "the band alone bounds far players");
        assertEquals(10, AnimatorLod.effectiveHz(10, 0));
        assertEquals(10, AnimatorLod.effectiveHz(10, 60), "the slower gate wins");
        assertEquals(5, AnimatorLod.effectiveHz(10, 5), "a cap below the band wins");
        assertEquals(30, AnimatorLod.effectiveHz(30, 144));
    }

    /** Evaluations accepted by the real limiter over a simulated loop of {@code fps} frames. */
    private static int evaluationsOver(double fps, double seconds, double distanceSquared, int configuredHz) {
        EvaluationRateLimiter<String> limiter = new EvaluationRateLimiter<>();
        int rateHz = AnimatorLod.effectiveHz(AnimatorLod.targetHz(distanceSquared), configuredHz);
        int accepted = 0;
        double dt = 1.0 / fps;
        String context = "state";
        for (double now = 0.0; now < seconds; now += dt) {
            boolean due = rateHz <= 0 || limiter.shouldEvaluate(now, rateHz, context, false);
            if (!due) {
                continue;
            }
            if (rateHz > 0) {
                limiter.evaluated(now, rateHz, context);
            }
            accepted++;
        }
        return accepted;
    }

    /**
     * The headline F5 case: the far band must be 10 Hz at 240 FPS, not the 40 Hz the old
     * {@code tick % 6} produced (240 FPS x 1/6 of the ticks). 10 seconds = 100 evaluations.
     */
    @Test
    void farBandStaysTenHertzAtHighFrameRates() {
        int accepted = evaluationsOver(240.0, 10.0, FAR_SQUARED + 1.0, 0);
        assertTrue(accepted >= 95 && accepted <= 105,
                "expected ~100 evaluations for 10 Hz over 10 s at 240 FPS, got " + accepted);
    }

    /** The middle band is 30 Hz at 144 FPS, not the 72 Hz of the old {@code tick % 2}. */
    @Test
    void middleBandStaysThirtyHertzAtHighFrameRates() {
        int accepted = evaluationsOver(144.0, 10.0, NEAR_SQUARED + 1.0, 0);
        assertTrue(accepted >= 295 && accepted <= 305,
                "expected ~300 evaluations for 30 Hz over 10 s at 144 FPS, got " + accepted);
    }

    /** A 30 FPS session gets the documented rate too, instead of the old 15/5 Hz. */
    @Test
    void documentedRateHoldsAtLowFrameRates() {
        int middle = evaluationsOver(30.0, 10.0, NEAR_SQUARED + 1.0, 0);
        assertTrue(middle >= 295 && middle <= 305,
                "30 Hz on a 30 FPS loop must evaluate about every frame, got " + middle);
        int far = evaluationsOver(30.0, 10.0, FAR_SQUARED + 1.0, 0);
        assertTrue(far >= 95 && far <= 105,
                "10 Hz on a 30 FPS loop must evaluate every third frame, got " + far);
    }

    /** The configured cap still bounds a near player: 60 Hz over a 144 FPS loop is 60 Hz. */
    @Test
    void configuredCapStillBoundsNearPlayers() {
        int accepted = evaluationsOver(144.0, 10.0, 0.0, 60);
        assertTrue(accepted >= 595 && accepted <= 605,
                "expected ~600 evaluations for the 60 Hz cap over 10 s, got " + accepted);
    }

    @Test
    void physicsCadenceFollowsTheSameBands() {
        assertEquals(AnimatorLod.PhysicsCadence.EVERY_FRAME, AnimatorLod.physicsCadence(0.0));
        assertEquals(AnimatorLod.PhysicsCadence.EVERY_FRAME, AnimatorLod.physicsCadence(NEAR_SQUARED));
        assertEquals(AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME,
                AnimatorLod.physicsCadence(NEAR_SQUARED + 1.0));
        assertEquals(AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME, AnimatorLod.physicsCadence(FAR_SQUARED));
        assertEquals(AnimatorLod.PhysicsCadence.FROZEN, AnimatorLod.physicsCadence(FAR_SQUARED + 1.0));

        assertTrue(AnimatorLod.PhysicsCadence.EVERY_FRAME.simulatesOn(0L));
        assertTrue(AnimatorLod.PhysicsCadence.EVERY_FRAME.simulatesOn(7L));
        assertTrue(AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME.simulatesOn(0L));
        assertFalse(AnimatorLod.PhysicsCadence.EVERY_OTHER_FRAME.simulatesOn(1L));
        assertFalse(AnimatorLod.PhysicsCadence.FROZEN.simulatesOn(0L));
        assertFalse(AnimatorLod.PhysicsCadence.FROZEN.simulatesOn(1000L));
    }
}
