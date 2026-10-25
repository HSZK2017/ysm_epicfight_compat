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

    private static final ThreadLocal<java.util.ArrayDeque<LivingEntity>> CURRENT_ENTITIES =
            ThreadLocal.withInitial(java.util.ArrayDeque::new);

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

            @Override
            public void endDraw() {
                clearCurrentEntity();
            }
        });
    }

    public static void setCurrentEntity(LivingEntity entity) {
        CURRENT_ENTITIES.get().push(entity);
    }

    public static void clearCurrentEntity() {
        java.util.ArrayDeque<LivingEntity> entities = CURRENT_ENTITIES.get();
        if (!entities.isEmpty()) {
            entities.pop();
        }
        if (entities.isEmpty()) {
            CURRENT_ENTITIES.remove();
        }
    }

    /** Discard all unfinished render scopes when the client leaves a world. */
    public static void resetCurrentEntities() {
        CURRENT_ENTITIES.remove();
    }

    /** The entity currently being drawn (null outside the mesh draw call). */
    public static LivingEntity getCurrentEntity() {
        return CURRENT_ENTITIES.get().peek();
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
        YSMRuntimeModel model = YSMRuntimeModel.get(modelId);
        if (snapshotPose) {
            // EntitySnapshot retains the same YSMMesh object but captures poses
            // independently. Nightfall and DevilMineCraft both draw that object
            // later, often in two passes, after another render has changed its
            // hidden flags. Keep every afterimage in the authored t=0 form.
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
