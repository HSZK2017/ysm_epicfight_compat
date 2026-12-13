package com.ysmef.compat.network;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the cadence contract of the periodic server-side model-selection diff.
 *
 * <p>Detecting a model switch costs a full player NBT serialization, so the diff must stay at one
 * check per player per 2 s ({@code DIFF_INTERVAL_TICKS} = 40) but may not put every player's check in
 * the same tick - that single-tick burst is the scalability defect this staggering fixes. The tests
 * pin both halves of that contract on the pure helper, without a server.
 */
class ModelSyncServerTest {

    private static final int INTERVAL = 40;

    @Test
    void everyPhaseIsDueExactlyOncePerInterval() {
        for (int phase = 0; phase < INTERVAL; phase++) {
            int due = 0;
            for (long tick = 0L; tick < INTERVAL; tick++) {
                if (ModelSyncServer.dueThisTick(tick, phase, INTERVAL)) {
                    due++;
                }
            }
            assertEquals(1, due, "phase " + phase + " must be checked exactly once per interval");
        }
    }

    @Test
    void phasesAreStaggeredSoOnlyOneIsDuePerTick() {
        // Interval phases = one player per tick: this is the property that flattens the former burst of
        // `players` NBT serializations in a single tick into 1/interval of them per tick.
        for (long tick = 0L; tick < 2L * INTERVAL; tick++) {
            int due = 0;
            for (int phase = 0; phase < INTERVAL; phase++) {
                if (ModelSyncServer.dueThisTick(tick, phase, INTERVAL)) {
                    due++;
                }
            }
            assertEquals(1, due, "tick " + tick + " must be due for exactly one phase");
        }
    }

    @Test
    void aPhaseIsDueEveryIntervalTicksWhateverTheStartingPoint() {
        // Negative and non-aligned starts exercise Math.floorMod: a server tick counter is a signed int
        // and nothing here may depend on it being non-negative or on the interval dividing it.
        long start = -3L * INTERVAL + 7L;
        for (int phase = 0; phase < INTERVAL; phase++) {
            long previous = Long.MIN_VALUE;
            for (long tick = start; tick < start + 5L * INTERVAL; tick++) {
                if (ModelSyncServer.dueThisTick(tick, phase, INTERVAL)) {
                    if (previous != Long.MIN_VALUE) {
                        assertEquals(INTERVAL, tick - previous,
                                "phase " + phase + " must keep a 2 s period");
                    }
                    previous = tick;
                }
            }
        }
    }

    @Test
    void aNonPositiveIntervalMeansEveryTick() {
        assertTrue(ModelSyncServer.dueThisTick(1234L, 7, 0));
        assertTrue(ModelSyncServer.dueThisTick(1234L, 7, -40));
    }
}
