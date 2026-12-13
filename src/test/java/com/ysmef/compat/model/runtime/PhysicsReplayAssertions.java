package com.ysmef.compat.model.runtime;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Physical and published-geometry invariants shared by real-model replays. */
final class PhysicsReplayAssertions {
    private PhysicsReplayAssertions() {}

    static int simulate(YsmMeshSecondaryMotion.State state, YsmMeshSecondaryMotion.PoseSource pose,
                        float dt, Vector3f velocity, float[] turn,
                        YsmDynamicBoneSolver.Colliders colliders) {
        int integrated = YsmMeshSecondaryMotion.simulate(state, pose, dt, velocity, turn, colliders);
        assertTrue(integrated > 0, "a replay must actually integrate model geometry");
        for (int i = 0; i < state.states.length; i++) {
            if (!state.integrated[i]) continue;
            var piece = state.parts.segments()[i];
            float angle = YsmDynamicBoneSolver.angleBetween(state.restDirections[i], state.states[i].direction);
            assertEquals(angle, state.states[i].lastAngle, 1.0E-3F, "actual swing on " + piece.boneName());
            assertEquals(Math.toDegrees(angle), state.lastDegrees[i], 0.06,
                    "published swing on " + piece.boneName());
            assertTrue(angle <= state.chainBudget[i] + 1.0E-3F, "chain limit on " + piece.boneName());
            if (state.limit[i] > 0) assertTrue(angle <= state.limit[i] + 1.0E-3F,
                    "per-bone limit on " + piece.boneName());

            // The actual published child transform must keep its hinge attached to its parent.
            Vector3f drawnHinge = new Vector3f(piece.bindAnchor());
            YsmMeshSecondaryMotion.transformPoint(state.deltas[i], drawnHinge, drawnHinge);
            Vector3f carriedHinge = new Vector3f(piece.bindAnchor());
            int parent = piece.parent();
            if (parent >= 0) YsmMeshSecondaryMotion.transformPoint(state.deltas[parent], carriedHinge, carriedHinge);
            assertEquals(0.0F, drawnHinge.distance(carriedHinge), 1.0E-4F,
                    "published hinge attachment on " + piece.boneName());

            // Remove only the parent's published carry, then read the centre through the mesh's
            // position reader. Its endpoint must be the endpoint of the integrated pendulum.
            Matrix4f own = new Matrix4f(state.jomlDeltas[i]);
            if (parent >= 0) own = new Matrix4f(state.jomlDeltas[parent]).invert().mul(own);
            Vector3f centre = new Vector3f(piece.bindPivot()).add(piece.bindRest());
            own.transformPosition(centre);
            YsmMeshSecondaryMotion.transformPoint(state.deformations[i], centre, centre);
            Vector3f posedHinge = YsmMeshSecondaryMotion.transformPoint(state.deformations[i],
                    piece.bindAnchor(), new Vector3f());
            Vector3f offset = new Vector3f(piece.bindPivot()).add(piece.bindRest()).sub(piece.bindAnchor());
            YsmMeshSecondaryMotion.transformDirection(state.deformations[i], offset, offset);
            Vector3f physical = new Vector3f(state.states[i].direction).mul(offset.length()).add(posedHinge);
            assertEquals(0.0F, centre.distance(physical), 1.0E-4F,
                    "physical centre against published geometry on " + piece.boneName());
        }
        return integrated;
    }
}
