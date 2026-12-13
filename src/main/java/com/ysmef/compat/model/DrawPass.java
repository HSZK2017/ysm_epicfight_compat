package com.ysmef.compat.model;

import com.ysmef.compat.mixin.accessor.RenderStateShardNameAccessorMixin;
import net.minecraft.client.renderer.RenderType;
import yesman.epicfight.api.client.model.Mesh;

/** Carries the caller's actual material and vertex semantics through every render backend. */
public record DrawPass(RenderType renderType, Mesh.DrawingFunction drawingFunction, RenderPathPolicy.Pass kind) {
    public static DrawPass of(RenderType renderType, Mesh.DrawingFunction drawingFunction,
                              boolean capture, boolean outline) {
        String name = ((RenderStateShardNameAccessorMixin) renderType).ysmef$name();
        return new DrawPass(renderType, drawingFunction, RenderPathPolicy.classify(name, capture, outline));
    }

    public boolean allowsDirectMaterial() {
        return RenderPathPolicy.directMaterial(kind, drawingFunction == Mesh.DrawingFunction.NEW_ENTITY);
    }
}
