package com.ysmef.compat.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.ysmef.compat.model.runtime.YSMRuntimeBridge;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import yesman.epicfight.client.events.engine.RenderEngine;
import yesman.epicfight.client.renderer.patched.entity.PatchedEntityRenderer;
import yesman.epicfight.world.capabilities.entitypatch.LivingEntityPatch;

/** Covers player, maid and other patched renderers, including cancelled and multi-pass draws. */
@Mixin(value = RenderEngine.class, remap = false)
public abstract class RenderEngineEntityScopeMixin {
    @Redirect(method = "renderEntityArmatureModel", at = @At(value = "INVOKE", target =
            "Lyesman/epicfight/client/renderer/patched/entity/PatchedEntityRenderer;render(Lnet/minecraft/world/entity/LivingEntity;Lyesman/epicfight/world/capabilities/entitypatch/LivingEntityPatch;Lnet/minecraft/client/renderer/entity/EntityRenderer;Lnet/minecraft/client/renderer/MultiBufferSource;Lcom/mojang/blaze3d/vertex/PoseStack;IF)V"))
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void ysmef$renderInEntityScope(PatchedEntityRenderer patched, LivingEntity entity,
            LivingEntityPatch patch, EntityRenderer renderer, MultiBufferSource buffer,
            PoseStack stack, int light, float partialTick) {
        YSMRuntimeBridge.withEntity(entity,
                () -> patched.render(entity, patch, renderer, buffer, stack, light, partialTick));
    }
}
