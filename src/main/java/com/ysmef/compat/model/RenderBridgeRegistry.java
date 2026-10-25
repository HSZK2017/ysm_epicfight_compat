package com.ysmef.compat.model;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import yesman.epicfight.api.client.model.Mesh;
import yesman.epicfight.api.model.Armature;
import yesman.epicfight.api.utils.math.OpenMatrix4f;
import yesman.epicfight.client.renderer.shader.compute.ComputeShaderSetup;

import javax.annotation.Nullable;

/**
 * Render-path bridges used by {@link YSMMesh#draw} to dispatch to the GPU /
 * CPU / Iris skinning paths without importing the gpu/cpu packages (breaking
 * the model &lt;-&gt; gpu/cpu package cycle; the render paths keep their one-way
 * data dependency on the model package).
 *
 * Implementations are registered through {@link RenderBridgeRegistry} in their
 * static initializer (render thread, before any draw can need them).
 *
 * The RealCamera vertex-capture check goes through here for the same reason:
 * the realcamera package reads converted meshes, so the draw path cannot import
 * it back. Its bridge registers the check at client setup.
 */
public final class RenderBridgeRegistry {

    /** The direct GPU skinning path (bone SSBO + skinning shader). */
    public interface GpuSkinRender {
        boolean tryRender(YSMMesh mesh, PoseStack poseStack, MultiBufferSource bufferSources,
                          ResourceLocation texture, int packedLight,
                          float r, float g, float b, float a, int overlay,
                          Armature armature, OpenMatrix4f[] poses);

        boolean isGuiEntityProjection();

        boolean isYsmPreviewMode();
    }

    /** The CPU skinning fallback path (CPU skin -> dynamic VBO -> cpu_skin shader). */
    public interface CpuSkinRender {
        boolean isForced();

        boolean tryRender(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                          int packedLight, float r, float g, float b, float a, int overlay,
                          Armature armature, OpenMatrix4f[] poses);

        boolean tryRenderLastResort(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                    int packedLight, float r, float g, float b, float a, int overlay,
                                    Armature armature, OpenMatrix4f[] poses);

        void pushCapturePass();

        void popCapturePass();
    }

    /** The optimized Iris compute path (joint-only pose uploads, no MAX_JOINTS cap). */
    public interface IrisSkinRender {
        boolean tryRender(YSMMesh mesh, ComputeShaderSetup setup, PoseStack poseStack,
                          MultiBufferSource bufferSources, RenderType renderType, int packedLight,
                          float r, float g, float b, float a, int overlay,
                          Armature armature, OpenMatrix4f[] poses);
    }

    /**
     * Whether a buffer source is RealCamera's vertex catcher (its binding probes and its
     * first-person body render), whose draws must be written into that buffer instead of
     * going through a direct-GL path.
     */
    public interface CameraCaptureProbe {
        boolean isCameraCapture(MultiBufferSource bufferSources);
    }

    /**
     * The runtime's part of one mesh draw (model.runtime implements it): the model's own bind
     * armature, the per-draw evaluation of its scripts and physics into the mesh's part
     * transforms, and the entity being drawn. The runtime compiles and evaluates the models
     * these meshes are converted from, so it sits above this package and is reached through
     * here, like the skinning paths.
     */
    public interface MeshRuntime {
        /** The model's own bind armature posed like {@code armature}, or null to draw on {@code armature}. */
        @Nullable
        Armature rebind(YSMMesh mesh, String modelId, Armature armature);

        /** Evaluate the mesh's model for this draw into its part transforms and hidden flags. */
        void apply(YSMMesh mesh, @Nullable Armature armature, OpenMatrix4f[] poses, boolean snapshotPose);

        /** The entity being drawn, or null outside an entity render. */
        @Nullable
        LivingEntity currentEntity();

        /** Close the entity scope the renderer opened for this draw. */
        void endDraw();
    }

    /** Before the runtime registers (and in tests without one): draw the mesh as converted. */
    private static final MeshRuntime NO_MESH_RUNTIME = new MeshRuntime() {
        @Override
        public Armature rebind(YSMMesh mesh, String modelId, Armature armature) {
            return null;
        }

        @Override
        public void apply(YSMMesh mesh, Armature armature, OpenMatrix4f[] poses, boolean snapshotPose) {
        }

        @Override
        public LivingEntity currentEntity() {
            return null;
        }

        @Override
        public void endDraw() {
        }
    };

    private static volatile GpuSkinRender gpu;
    private static volatile CpuSkinRender cpu;
    private static volatile IrisSkinRender iris;
    private static volatile CameraCaptureProbe cameraCapture;
    private static volatile MeshRuntime meshRuntime = NO_MESH_RUNTIME;

    private RenderBridgeRegistry() {}

    public static void registerGpu(GpuSkinRender bridge) {
        gpu = bridge;
    }

    public static void registerCpu(CpuSkinRender bridge) {
        cpu = bridge;
    }

    public static void registerIris(IrisSkinRender bridge) {
        iris = bridge;
    }

    public static void registerCameraCapture(CameraCaptureProbe probe) {
        cameraCapture = probe;
    }

    public static void registerMeshRuntime(MeshRuntime runtime) {
        meshRuntime = runtime == null ? NO_MESH_RUNTIME : runtime;
    }

    public static GpuSkinRender gpu() {
        return gpu;
    }

    public static CpuSkinRender cpu() {
        return cpu;
    }

    public static IrisSkinRender iris() {
        return iris;
    }

    /** Never null: the no-op runtime until model.runtime registers its own. */
    public static MeshRuntime meshRuntime() {
        return meshRuntime;
    }

    /** False when no probe is registered (RealCamera bridge not set up), like a draw RealCamera never sees. */
    public static boolean isCameraCapture(MultiBufferSource bufferSources) {
        CameraCaptureProbe probe = cameraCapture;
        return probe != null && probe.isCameraCapture(bufferSources);
    }
}
