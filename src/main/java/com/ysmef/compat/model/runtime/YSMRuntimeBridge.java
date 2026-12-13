package com.ysmef.compat.model.runtime;

import com.ysmef.compat.access.YSMBattleMode;
import com.ysmef.compat.model.RenderBridgeRegistry;
import com.ysmef.compat.model.YSMMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import yesman.epicfight.api.animation.Pose;
import yesman.epicfight.api.client.model.MeshPart;
import yesman.epicfight.api.model.Armature;
import yesman.epicfight.api.utils.math.OpenMatrix4f;
import yesman.epicfight.model.armature.HumanoidArmature;

import java.util.Map;

/**
 * Per-frame bridge between the Epic Fight render pipeline and the YSM script
 * evaluator. The patched renderer records the player currently being drawn
 * (single render thread, sequential per entity); when a YSMMesh is about to draw,
 * its model's scripts are evaluated for that player and the resulting per-part
 * hidden flags / bind-space delta transforms are pushed into the mesh.
 */
public final class YSMRuntimeBridge {

    private static final RenderScope<LivingEntity> ENTITY_SCOPE = new RenderScope<>();
    private static long frameId;
    private static double frameSeconds;

    private YSMRuntimeBridge() {}

    /**
     * Hand {@link YSMMesh#draw} the runtime's part of a draw. The mesh class sits below this
     * package (the runtime reads converted meshes), so it reaches the runtime through
     * {@link RenderBridgeRegistry} instead of calling this class. Must run at client setup,
     * before the first converted mesh is drawn; until then meshes draw as converted.
     */
    public static void registerMeshRuntime() {
        RenderBridgeRegistry.registerMeshRuntime(new RenderBridgeRegistry.MeshRuntime() {
            @Override
            public Armature rebind(YSMMesh mesh, String modelId, Armature armature) {
                // The pose Epic Fight last set on its own armature, re-applied to the model's
                // bind armature (joint pivots from the YSM bones, same rotations and topology).
                Pose captured = YsmBindArmature.findPose(armature);
                if (captured == null) {
                    return null;
                }
                HumanoidArmature bind = YsmBindArmature.getArmature(modelId, mesh);
                if (bind == null) {
                    return null;
                }
                bind.setPose(captured);
                return bind;
            }

            @Override
            public void apply(YSMMesh mesh, Armature armature, OpenMatrix4f[] poses, boolean snapshotPose) {
                YSMRuntimeBridge.apply(mesh, armature, poses, snapshotPose);
            }

            @Override
            public LivingEntity currentEntity() {
                return getCurrentEntity();
            }

        });
    }

    /** Scope belongs to the entire entity render, not to mesh selection or any one draw. */
    public static void withEntity(LivingEntity entity, Runnable render) {
        try (var scope = ENTITY_SCOPE.open(entity)) {
            render.run();
        }
    }

    /** Called once at RenderTick.START; all passes use the same monotonic timestamp. */
    public static void beginFrame() {
        frameId++;
        frameSeconds = System.nanoTime() / 1.0E9D;
    }

    static long frameId() { return frameId; }
    static double frameSeconds() { return frameSeconds; }

    /** Discard all unfinished render scopes when the client leaves a world. */
    public static void resetCurrentEntities() {
        ENTITY_SCOPE.clear();
    }

    /** Capture from the snapshot owner, never from flags left behind by a different player. */
    public static void captureSnapshot(YSMMesh mesh, OpenMatrix4f[] poses, LivingEntity entity) {
        String id = mesh.getRuntimeModelId();
        if (id == null || poses == null) return;
        YSMRuntimeModel model = YSMRuntimeModel.getIfReady(id);
        if (model != null) {
            var hidden = entity instanceof Player player
                    ? model.snapshotHiddenBoneNames(player, Minecraft.getInstance().getFrameTime())
                    : model.defaultHiddenBoneNames();
            mesh.captureSnapshotVisibility(poses, hidden);
        }
    }

    /** The entity currently being drawn (null outside the mesh draw call). */
    public static LivingEntity getCurrentEntity() {
        return ENTITY_SCOPE.current();
    }

    /**
     * Evaluate the YSM scripts for the entity currently being rendered and apply
     * the results (per-part hidden flags and transforms) to the mesh. No-op when
     * there is no current entity or no runtime data for the mesh's model.
     *
     * In Epic Fight battle mode no YSM script animation runs. Parallel scale
     * scripts are evaluated with the player's selected model variables to choose
     * visible parts, while Epic Fight supplies the deformation.
     */
    public static void apply(YSMMesh mesh, Armature armature, OpenMatrix4f[] poses,
                             boolean snapshotPose) {
        mesh.clearRuntimeTransforms();
        String modelId = mesh.getRuntimeModelId();
        if (modelId == null) {
            return;
        }
        if (snapshotPose && mesh.restoreSnapshotVisibility(poses)) return;
        YSMRuntimeModel model = YSMRuntimeModel.getIfReady(modelId);
        if (snapshotPose) {
            // An independent array from another mod may not have an EF creation event.
            if (model != null) {
                model.applyDefaultVisibility(mesh);
            }
            return;
        }
        LivingEntity entity = getCurrentEntity();
        if (entity == null) {
            return;
        }
        if (YSMBattleMode.isBattleMode(entity)) {
            if (model != null) {
                if (entity instanceof Player player) {
                    // Honor the model's v.* and v.roaming.* customization choices and
                    // the props of a playing wheel animation.
                    model.applyEntityVisibility(mesh, player, Minecraft.getInstance().getFrameTime());
                } else {
                    model.applyDefaultVisibility(mesh);
                }
                // Secondary motion for the mesh that is actually on screen: this is the
                // only path that draws the converted mesh, so it is the only path where
                // swinging its hair and cloth can be seen. Written after the visibility
                // pass because it writes the same per-part transforms. The armature comes
                // along because the physics places pivots and collision volumes in the
                // mesh's bind space through each joint's toOrigin.
                YsmMeshSecondaryMotion.apply(mesh, model, entity, armature, poses);
            } else {
                unhideAllBoneParts(mesh);
            }
            return;
        }
        if (model == null) {
            return;
        }
        float partialTick = Minecraft.getInstance().getFrameTime();
        model.animatorFor(entity).apply(mesh, entity, poses, partialTick);
    }

    /**
     * Restore full visibility of every per-bone part, undoing any hidden flags
     * the script evaluator set in previous frames.
     */
    private static void unhideAllBoneParts(YSMMesh mesh) {
        for (Map.Entry<String, MeshPart> entry : mesh.getPartEntrySetSafe()) {
            if (entry.getKey().startsWith(YSMMesh.BONE_PART_PREFIX)) {
                entry.getValue().setHidden(false);
            }
        }
    }
}
