package com.ysmef.compat.model;

import yesman.epicfight.api.animation.Joint;
import yesman.epicfight.api.model.Armature;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Hands the YSM mesh's posed palm joints to Epic Fight's later item layer.
 *
 * <p>EF poses the patch armature, draws the mesh, then renders its layers with
 * the patch's original pose array. The YSM mesh reposes the same animation on
 * model-sized joints during draw, but that array is not passed to the layers.
 * A render scope ties the two stages to the same entity and patch; copied hand
 * matrices also survive another entity posing the shared model armature.
 *
 * <p><b>Allocation shape (F4).</b> {@link #capture} runs once per YSM mesh draw.
 * It copies the grip joints and the addon layer's name-&gt;matrix table before
 * the draw returns: another entity may re-pose the shared model armature before
 * the item layer runs. Matrix objects, scopes and snapshots are pooled per
 * render thread, so the steady-state draw allocates neither the ~48-object
 * snapshot nor a fresh grip array; the {@link Scope} is recycled as well.
 */
public final class YsmWeaponPoseBridge {
    private static final String[] GRIP_JOINTS = {"Tool_R", "Tool_L", "Hand_R", "Hand_L"};
    private static final Map<Armature, JointLayout> ITEM_LAYOUTS =
            new com.google.common.collect.MapMaker().weakKeys().makeMap();

    /**
     * Active render scopes (stack, render thread only). The empty deque is kept
     * attached to the thread instead of being removed on the last end(): this
     * avoids allocating one ArrayDeque per entity draw, and the recycled scopes
     * below are nulled so no entity/patch is retained.
     */
    private static final ThreadLocal<ArrayDeque<Scope>> SCOPES = new ThreadLocal<>();
    private static final ThreadLocal<ArrayDeque<Scope>> SCOPE_POOL = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<Snapshot>> SNAPSHOT_POOL = ThreadLocal.withInitial(ArrayDeque::new);
    /** One nested scope/snapshot per depth would be enough; the cap only bounds an unbalanced caller. */
    private static final int POOL_LIMIT = 8;

    private YsmWeaponPoseBridge() {}

    private static ArrayDeque<Scope> scopes() {
        ArrayDeque<Scope> scopes = SCOPES.get();
        if (scopes == null) {
            scopes = new ArrayDeque<>();
            SCOPES.set(scopes);
        }
        return scopes;
    }

    public static void begin(Object entity, Object patch) {
        Scope scope = SCOPE_POOL.get().pollFirst();
        if (scope == null) {
            scope = new Scope(entity, patch);
        } else {
            scope.reset(entity, patch);
        }
        scopes().push(scope);
    }

    public static void end() {
        ArrayDeque<Scope> scopes = SCOPES.get();
        if (scopes == null || scopes.isEmpty()) {
            return;
        }
        Scope scope = scopes.pop();
        // The snapshot is only reachable through its scope; once the scope is
        // popped, no caller can still read it (posesFor/posesForCurrentItem
        // return copies), so it is safe to recycle here.
        scope.releaseSnapshot();
        scope.clear();
        ArrayDeque<Scope> pool = SCOPE_POOL.get();
        if (pool.size() < POOL_LIMIT) {
            pool.push(scope);
        }
    }

    /** Called only after the mesh has posed its rebound armature for this draw. */
    public static void capture(Object entity, Armature source, OpenMatrix4f[] sourcePoses, Armature rebound) {
        ArrayDeque<Scope> scopes = SCOPES.get();
        Scope scope = scopes == null ? null : scopes.peek();
        if (scope == null || scope.entity != entity || source == null || rebound == null
                || sourcePoses == null || sourcePoses != source.getPoseMatrices()) {
            return;
        }
        Snapshot snapshot = scope.snapshot;
        if (snapshot == null) {
            snapshot = SNAPSHOT_POOL.get().pollFirst();
            if (snapshot == null) {
                snapshot = new Snapshot();
            }
        }
        // Copy the grip joints used by Epic Fight's ordinary held-item layers.
        OpenMatrix4f[] reboundPoses = rebound.getPoseMatrices();
        boolean found = false;
        for (int i = 0; i < GRIP_JOINTS.length; i++) {
            Joint joint = rebound.searchJointByName(GRIP_JOINTS[i]);
            boolean present = joint != null && joint.getId() >= 0 && joint.getId() < reboundPoses.length
                    && reboundPoses[joint.getId()] != null;
            snapshot.gripPresent[i] = present;
            if (present) {
                snapshot.grips[i].load(reboundPoses[joint.getId()]);
                found = true;
            }
        }
        if (!found) {
            recycleSnapshot(snapshot);
            scope.snapshot = null;
            return;
        }
        snapshot.prepare(source, sourcePoses);
        captureItemJoints(snapshot, rebound, reboundPoses);
        scope.snapshot = snapshot;
    }

    /**
     * Return a private pose array for the item layer. EF still uses its patch to
     * choose the parent joint and the item's own correction transform; only the
     * named palm/tool joint matrices change. Holstered items on other joints keep
     * their original placement.
     */
    public static OpenMatrix4f[] posesFor(Object entity, Object patch, Armature source,
                                          OpenMatrix4f[] poses) {
        ArrayDeque<Scope> scopes = SCOPES.get();
        Scope scope = scopes == null ? null : scopes.peek();
        if (scope == null || scope.entity != entity || scope.patch != patch || scope.snapshot == null
                || scope.snapshot.source != source || scope.snapshot.sourcePoses != poses || poses == null) {
            return poses;
        }
        return replaceGrips(scope.snapshot, source, poses);
    }

    /**
     * Addon item renderers can ignore the pose array supplied by EF's layer and
     * read the patch armature again after calling setPose. Redirect only those
     * reads made while this player's held-item layer is executing. In particular,
     * body, armor, and another entity's armature must keep their original poses.
     */
    public static OpenMatrix4f[] posesForCurrentItem(Armature source, OpenMatrix4f[] poses) {
        ArrayDeque<Scope> scopes = SCOPES.get();
        Scope scope = scopes == null ? null : scopes.peek();
        if (scope == null || scope.itemLayerDepth == 0 || scope.snapshot == null
                || scope.snapshot.source != source || scope.snapshot.sourcePoses != poses) {
            return poses;
        }
        Snapshot snapshot = scope.snapshot;
        OpenMatrix4f[] result = poses.clone();
        replaceItemJointTree(source.rootJoint, poses, result, snapshot, null);
        return result;
    }

    public static boolean beginItemLayer(Object entity, Object patch, Armature source) {
        ArrayDeque<Scope> scopes = SCOPES.get();
        Scope scope = scopes == null ? null : scopes.peek();
        if (scope != null && scope.entity == entity && scope.patch == patch
                && scope.snapshot != null && scope.snapshot.source == source) {
            scope.itemLayerDepth++;
            return true;
        }
        return false;
    }

    public static void endItemLayer(boolean entered) {
        if (!entered) {
            return;
        }
        ArrayDeque<Scope> scopes = SCOPES.get();
        Scope scope = scopes == null ? null : scopes.peek();
        if (scope != null && scope.itemLayerDepth > 0) {
            scope.itemLayerDepth--;
        }
    }

    private static void recycleSnapshot(Snapshot snapshot) {
        snapshot.release();
        ArrayDeque<Snapshot> pool = SNAPSHOT_POOL.get();
        if (pool.size() < POOL_LIMIT) {
            pool.push(snapshot);
        }
    }

    /**
     * Freeze the rebound-joint table before another entity can pose the armature.
     * The joint layout belongs to the armature; only the matrix values and
     * presence flags change as that armature is posed.
     */
    private static void captureItemJoints(Snapshot snapshot, Armature rebound, OpenMatrix4f[] reboundPoses) {
        JointLayout layout = ITEM_LAYOUTS.computeIfAbsent(rebound, JointLayout::of);
        snapshot.layout = layout;
        int count = layout.poseIds().length;
        if (snapshot.itemJoints.length < count) {
            int oldLength = snapshot.itemJoints.length;
            snapshot.itemJoints = Arrays.copyOf(snapshot.itemJoints, count);
            snapshot.itemPresent = new boolean[count];
            for (int i = oldLength; i < count; i++) {
                snapshot.itemJoints[i] = new OpenMatrix4f();
            }
        }
        for (int i = 0; i < count; i++) {
            int id = layout.poseIds()[i];
            snapshot.itemPresent[i] = id >= 0 && id < reboundPoses.length && reboundPoses[id] != null;
            if (snapshot.itemPresent[i]) {
                snapshot.itemJoints[i].load(reboundPoses[id]);
            }
        }
    }

    private static OpenMatrix4f[] replaceGrips(Snapshot snapshot, Armature source, OpenMatrix4f[] poses) {
        OpenMatrix4f[] result = null;
        for (int i = 0; i < GRIP_JOINTS.length; i++) {
            if (!snapshot.gripPresent[i]) {
                continue;
            }
            Joint sourceJoint = source.searchJointByName(GRIP_JOINTS[i]);
            if (sourceJoint == null || sourceJoint.getId() < 0
                    || sourceJoint.getId() >= poses.length) {
                continue;
            }
            if (result == null) {
                result = poses.clone();
            }
            result[sourceJoint.getId()] = new OpenMatrix4f(snapshot.grips[i]);
        }
        return result == null ? poses : result;
    }

    /** Rebase extra weapon bones on their nearest YSM-sized parent joint. */
    private static void replaceItemJointTree(Joint joint, OpenMatrix4f[] sourcePoses,
                                             OpenMatrix4f[] result, Snapshot snapshot,
                                             OpenMatrix4f parentDelta) {
        if (joint == null) {
            return;
        }
        int id = joint.getId();
        OpenMatrix4f delta = parentDelta;
        if (id >= 0 && id < sourcePoses.length && sourcePoses[id] != null) {
            Integer index = snapshot.layout.indexByName().get(joint.getName());
            if (index != null && snapshot.itemPresent[index]) {
                OpenMatrix4f rebound = snapshot.itemJoints[index];
                result[id] = new OpenMatrix4f(rebound);
                if (Math.abs(sourcePoses[id].determinant()) > 1.0E-6F) {
                    delta = OpenMatrix4f.mul(rebound, OpenMatrix4f.invert(sourcePoses[id], null), null);
                }
            } else if (delta != null) {
                result[id] = OpenMatrix4f.mul(delta, sourcePoses[id], null);
            }
        }
        for (Joint child : joint.getSubJoints()) {
            replaceItemJointTree(child, sourcePoses, result, snapshot, delta);
        }
    }

    /** Pooled per-entity scope; the entity/patch references are cleared on recycle. */
    private static final class Scope {
        private Object entity;
        private Object patch;
        private Snapshot snapshot;
        private int itemLayerDepth;

        private Scope(Object entity, Object patch) {
            reset(entity, patch);
        }

        private void reset(Object entity, Object patch) {
            this.entity = entity;
            this.patch = patch;
            this.snapshot = null;
            this.itemLayerDepth = 0;
        }

        private void clear() {
            this.entity = null;
            this.patch = null;
        }

        private void releaseSnapshot() {
            if (snapshot != null) {
                recycleSnapshot(snapshot);
                snapshot = null;
            }
        }
    }

    /**
     * Pooled pose snapshot for one scope. The grip matrices are reused across
     * captures, as are the matrices in the rebound-joint table.
     * References are cleared when the snapshot is recycled so the
     * thread-local pool cannot pin armatures or pose arrays.
     */
    private static final class Snapshot {
        private Armature source;
        private OpenMatrix4f[] sourcePoses;
        private final OpenMatrix4f[] grips = new OpenMatrix4f[GRIP_JOINTS.length];
        private final boolean[] gripPresent = new boolean[GRIP_JOINTS.length];
        private OpenMatrix4f[] itemJoints = new OpenMatrix4f[0];
        private boolean[] itemPresent = new boolean[0];
        private JointLayout layout;

        private Snapshot() {
            for (int i = 0; i < grips.length; i++) {
                grips[i] = new OpenMatrix4f();
            }
        }

        private void prepare(Armature source, OpenMatrix4f[] sourcePoses) {
            this.source = source;
            this.sourcePoses = sourcePoses;
        }

        private void release() {
            this.source = null;
            this.sourcePoses = null;
            this.layout = null;
        }
    }

    private record JointLayout(int[] poseIds, Map<String, Integer> indexByName) {
        static JointLayout of(Armature armature) {
            Map<String, Integer> indices = new HashMap<>();
            ArrayList<Integer> ids = new ArrayList<>();
            armature.rootJoint.iterSubJoints(joint -> {
                indices.put(joint.getName(), ids.size());
                ids.add(joint.getId());
            });
            return new JointLayout(ids.stream().mapToInt(Integer::intValue).toArray(), indices);
        }
    }
}
