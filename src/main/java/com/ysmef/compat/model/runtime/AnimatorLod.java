package com.ysmef.compat.model.runtime;

/**
 * The distance bands shared by the runtime's per-frame work, and the cadence each band buys.
 *
 * <p>Two very different costs are paid per drawn player every frame: the script/animation
 * evaluation ({@link YSMPlayerAnimator}) and the secondary-motion simulation
 * ({@code YsmMeshSecondaryMotion}). The band boundaries belong to both - the animator's
 * documentation has always promised 30/10 Hz beyond 40/64 blocks - so they are defined once
 * here instead of as two sets of constants that can drift apart.
 *
 * <h2>Why Hz and not {@code tick % n}</h2>
 *
 * <p>The previous distance gate was {@code entity.tickCount % 2} (beyond 40 blocks) and
 * {@code % 6} (beyond 64), evaluated once per <b>render frame</b>. A modulo of the tick
 * counter opens a window for a whole tick, so every frame inside the window evaluated:
 * the achieved rate was {@code fps * passingTicksPerSecond / 20}, i.e. 30/10 Hz only at
 * 60 FPS and 72/24 Hz at 144 FPS. The rate therefore depended on the one thing a slow
 * player can least afford and a fast player should not be punished for - the frame rate.
 * A rate has to be expressed in Hz and scheduled against time, which is exactly what
 * {@link com.ysmef.compat.animation.EvaluationRateLimiter} does with its carried deadline
 * phase; this class only answers "which Hz does this distance deserve".
 *
 * <p>Everything here is a pure function of its arguments (no Minecraft, no clock), so the
 * rules can be pinned by {@code AnimatorLodTest} without a game runtime.
 */
final class AnimatorLod {

    /** Within this many blocks (inclusive) nothing is throttled. */
    static final double NEAR_DISTANCE = 40.0D;
    /** Beyond this many blocks the slowest band applies. */
    static final double FAR_DISTANCE = 64.0D;

    /** Target evaluation rate inside the 40-64 block band. */
    static final int MID_HZ = 30;
    /** Target evaluation rate beyond the 64 block band. */
    static final int FAR_HZ = 10;

    private static final double NEAR_DISTANCE_SQUARED = NEAR_DISTANCE * NEAR_DISTANCE;
    private static final double FAR_DISTANCE_SQUARED = FAR_DISTANCE * FAR_DISTANCE;

    /**
     * The evaluation rate the distance alone justifies, in Hz; 0 means "every frame".
     *
     * <p>The boundaries keep the previous behaviour exactly: a player at exactly 40 blocks is
     * near (the old code tested {@code > 40*40}), one at exactly 64 blocks is in the middle
     * band ({@code > 40*40} but not {@code > 64*64}), and only strictly farther is slow.
     * A non-finite distance (an entity mid-teleport, a degenerate bounding box) is treated as
     * near rather than as infinitely far, because evaluating one extra frame is harmless while
     * freezing the animation of a player standing next to the camera is not.
     *
     * @param distanceSquared squared distance in blocks, as returned by
     *                        {@code Entity#distanceToSqr}
     */
    static int targetHz(double distanceSquared) {
        if (!(distanceSquared > NEAR_DISTANCE_SQUARED)) {
            return 0;
        }
        return distanceSquared > FAR_DISTANCE_SQUARED ? FAR_HZ : MID_HZ;
    }

    /**
     * The stricter of the distance rate and the user's global cap.
     *
     * <p>0 means unlimited on either side, so the band supplies the rate when no cap is
     * configured - which is the default - and the cap still bounds near players when it is.
     * The result is "the slower of the two", exactly what both settings' documentation
     * promises; a single limiter then enforces it, so the two gates cannot multiply into a
     * cadence neither setting asked for.
     */
    static int effectiveHz(int distanceHz, int configuredHz) {
        if (distanceHz <= 0) {
            return configuredHz;
        }
        if (configuredHz <= 0) {
            return distanceHz;
        }
        return Math.min(distanceHz, configuredHz);
    }

    /** What per-render-frame work the secondary-motion simulation may do at a distance. */
    enum PhysicsCadence {
        /** Near: integrate every frame, as before. */
        EVERY_FRAME,
        /** 40-64 blocks: integrate every second drawn frame (the solver already clamps dt). */
        EVERY_OTHER_FRAME,
        /** Beyond 64 blocks: do not integrate; redraw the last computed swing. */
        FROZEN;

        /** Whether the simulation should run for the given frame index (a per-state counter). */
        boolean simulatesOn(long frameIndex) {
            return switch (this) {
                case EVERY_FRAME -> true;
                // Deterministic parity rather than a frame-time deadline: the solver integrates
                // dt, so skipping one frame and integrating twice the step is time-correct
                // (YsmDynamicBoneSolver clamps a long step), while a second rate limiter here
                // would only add bookkeeping to the render thread.
                case EVERY_OTHER_FRAME -> (frameIndex & 1L) == 0L;
                case FROZEN -> false;
            };
        }
    }

    /**
     * The physics cadence for a distance.
     *
     * <p>Frozen beyond 64 blocks deliberately, even though a player that far away can still
     * be on screen at high render distances: at that size a hair swing is below a pixel, and
     * the model keeps the last pose it computed (the mesh rewrite in
     * {@code YsmMeshSecondaryMotion.apply} still runs) rather than snapping to its bind pose.
     * Integrating there is the single most expensive per-model work in battle mode - every
     * segment's collision test against every body volume - so it is the first thing to cut.
     * The animator uses the same two boundaries, so a model changes both cadences at once.
     */
    static PhysicsCadence physicsCadence(double distanceSquared) {
        int hz = targetHz(distanceSquared);
        if (hz <= 0) {
            return PhysicsCadence.EVERY_FRAME;
        }
        return hz >= MID_HZ ? PhysicsCadence.EVERY_OTHER_FRAME : PhysicsCadence.FROZEN;
    }

    private AnimatorLod() {}
}
