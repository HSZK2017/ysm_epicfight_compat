package com.ysmef.compat.mixin;

import com.ysmef.compat.model.YSMMesh;
import com.ysmef.compat.model.runtime.YSMRuntimeBridge;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yesman.epicfight.api.utils.EntitySnapshot;
import yesman.epicfight.world.capabilities.entitypatch.LivingEntityPatch;

/** Epic Fight snapshots retain the shared mesh and a private pose array, but no visibility flags. */
@Mixin(value = EntitySnapshot.class, remap = false)
public abstract class EntitySnapshotVisibilityMixin {
    @Shadow @Final protected EntitySnapshot.RenderableFigure entityFigure;

    @Inject(method = "<init>(Lyesman/epicfight/world/capabilities/entitypatch/LivingEntityPatch;)V",
            at = @At("RETURN"), require = 1)
    private void ysmef$captureVisibility(LivingEntityPatch<?> patch, CallbackInfo ci) {
        if (entityFigure.mesh() instanceof YSMMesh mesh) {
            var snapshot = (EntitySnapshot<?>) (Object) this;
            YSMRuntimeBridge.captureSnapshot(mesh, snapshot.poseMatrices(), patch.getOriginal());
        }
    }
}
