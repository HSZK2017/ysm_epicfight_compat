package com.ysmef.compat.model;

/** Pure policy. Backends still validate their own hardware and shader availability. */
public final class RenderPathPolicy {
    public enum Pass { MATERIAL, CUSTOM, OUTLINE, CAPTURE }

    private RenderPathPolicy() {}

    public static Pass classify(String renderType, boolean capture, boolean outline) {
        if (capture) return Pass.CAPTURE;
        if (outline) return Pass.OUTLINE;
        if (renderType == null) return Pass.CUSTOM;
        return switch (renderType) {
            case "entity_solid", "entity_cutout", "entity_cutout_no_cull", "entity_translucent",
                    "entity_translucent_cull" -> Pass.MATERIAL;
            default -> Pass.CUSTOM;
        };
    }

    public static boolean directMaterial(Pass pass, boolean newEntityFormat) {
        return pass == Pass.MATERIAL && newEntityFormat;
    }

    public static boolean preferCpu(boolean gui, int vertices, int maximumCpuVertices) {
        return gui || vertices <= maximumCpuVertices;
    }
}
