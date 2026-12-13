package com.ysmef.compat.cpu;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.PoseStack;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.model.YSMMesh;
import com.ysmef.compat.model.DrawPass;
import com.ysmef.compat.model.library.YSMMeshLibrary;
import com.ysmef.compat.mixin.accessor.RenderSystemAccessorMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import yesman.epicfight.api.client.model.Mesh;
import yesman.epicfight.api.client.model.SkinnedMesh.SkinnedMeshPart;
import yesman.epicfight.api.client.model.VertexBuilder;
import yesman.epicfight.api.animation.Joint;
import yesman.epicfight.api.model.Armature;
import yesman.epicfight.api.utils.math.OpenMatrix4f;
import yesman.epicfight.api.utils.math.Vec4f;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * CPU skinning render path for converted YSM-EF meshes.
 *
 * This is the replacement for Epic Fight's CPU skinning fallback
 * ({@code SkinnedMesh#drawPosed}, which renders the converted meshes with
 * missing faces). Every frame the CPU composes the same per-vertex matrices
 * the GPU path builds (joint pose x toOrigin x per-part YSM bind-space
 * delta - verified numerically identical to Epic Fight's compute shader
 * product), skins each vertex into a reused direct ByteBuffer, streams it
 * into a per-mesh dynamic VBO and issues a single glDrawArrays through
 * {@code cpu_skin.vsh}. Hidden parts are simply not written.
 *
 * Unlike Epic Fight's compute path this needs no compute shader, and unlike
 * the GPU path (bone SSBO + skinning shader) it needs no SSBO either - the
 * minimum is desktop OpenGL 3.3 / OpenGL ES 3.0 - and its memory footprint is
 * one dynamic VBO plus one CPU buffer per mesh (24 bytes per vertex), which
 * also keeps working on machines with very little free memory. Because the
 * whole model stays one draw call there is no per-part buffer churn.
 *
 * The poseStack is applied on the CPU - the same contract Epic Fight's
 * drawPosed uses - so the shader receives plain RenderSystem proj/modelView
 * uniforms like the vanilla entity shader. Unlike the GPU path this needs no
 * poseStack/camera reconstruction, so the path also renders in-GUI previews
 * and render chains whose poseStack does not carry the entity-camera
 * translation (e.g. Touhou Little Maid). Only shader packs (the custom
 * program would bypass the pack's shaders) make the path step aside; when it
 * declines, the caller keeps Epic Fight's original drawPosed behavior (which
 * YSMMesh routes through a cache-independent TRIANGLES render type).
 */
public final class YsmCpuRenderPath {

    // Registered on first class load (render thread, when the path is first
    // used): resource release goes through the MeshReleaser interface and the
    // draw dispatch through RenderBridgeRegistry, so the model package never
    // imports this class (the model <-> gpu/cpu package cycle is broken).
    static {
        com.ysmef.compat.model.library.YSMMeshLibrary.registerMeshReleaser(new com.ysmef.compat.model.MeshReleaser() {
            @Override
            public void disposeMesh(YSMMesh mesh) {
                YsmCpuRenderPath.disposeMesh(mesh);
            }

            @Override
            public void disposeAll() {
                YsmCpuRenderPath.disposeAll();
            }
        });
        com.ysmef.compat.model.RenderBridgeRegistry.registerCpu(new com.ysmef.compat.model.RenderBridgeRegistry.CpuSkinRender() {
            @Override
            public boolean isForced() {
                return YsmCpuRenderPath.isForced();
            }

            @Override
            public boolean tryRender(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                     int packedLight, float r, float g, float b, float a, int overlay,
                                     Armature armature, OpenMatrix4f[] poses, DrawPass pass) {
                return YsmCpuRenderPath.tryRender(mesh, poseStack, drawingFunction,
                        packedLight, r, g, b, a, overlay, armature, poses, pass);
            }

            @Override
            public boolean tryRenderLastResort(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                               int packedLight, float r, float g, float b, float a, int overlay,
                                               Armature armature, OpenMatrix4f[] poses, DrawPass pass) {
                return YsmCpuRenderPath.tryRenderLastResort(mesh, poseStack, drawingFunction,
                        packedLight, r, g, b, a, overlay, armature, poses, pass);
            }

        });
    }

    /**
     * Load this class, which is what registers the path.
     *
     * <p>The registration is in the static initializer above, so this path used to exist only once
     * something touched the class - and the only thing that ever did was
     * {@code SkinnedMeshCpuRenderMixin}, which fires when Epic Fight calls {@code drawPosed}. With
     * Epic Fight's {@code use_compute_shader} enabled that never happens, so {@code cpu()} stayed
     * null for the whole session: {@code -Dysm_ef_compat.force_cpu_render} and the GPU path that
     * registers beside this one both silently did nothing.
     *
     * <p>The body is deliberately empty: loading the class is the whole effect. See
     * {@code YSMCompatClientEvents}, which is where the load is now stated on purpose.
     */
    public static void ensureRegistered() {
        // Loading this class runs the static initializer above.
    }

    private static final float[] projScratch = new float[16];
    private static final float[] mvScratch = new float[16];
    private static final float[] ivrScratch = new float[9];
    private static final Vector3f[] currentLights = new Vector3f[2];

    // The caches below are render-thread only and deliberately unsynchronized
    // (F11): tryRender runs during entity rendering and every mutator
    // (disposeMesh/disposeAll) is reached through the MeshReleaser contract,
    // which YSMMeshLibrary invokes from the client tick / reload listener - the
    // same render thread. Mesh keys are strong identities; armature keys are
    // weak identities so these derived matrices cannot pin an evicted skeleton.
    /** CPU-path resources per mesh instance (one YSMMesh instance per model, shared by all players). */
    private static final Map<YSMMesh, YsmCpuMesh> CPU_MESHES = new IdentityHashMap<>();
    /** Meshes whose upload failed; never retried until the mesh is rebuilt. */
    private static final Set<YSMMesh> UNSUPPORTED = ConcurrentHashMap.newKeySet();
    /** Per-armature to-origin matrices (joint space -> model space), keyed by armature identity. */
    private static final Map<Armature, OpenMatrix4f[]> TO_ORIGIN_CACHE = new com.google.common.collect.MapMaker().weakKeys().makeMap();
    /** Per-armature pose length, keyed by armature identity. */
    private static final Map<Armature, Integer> POSE_LENGTH_CACHE = new com.google.common.collect.MapMaker().weakKeys().makeMap();

    // Per-frame skinning scratch. Render thread only - the same ownership model
    // Epic Fight's own drawPosed uses for its static scratch vectors.
    private static OpenMatrix4f[] TOTAL = allocateScratch(32);
    private static final OpenMatrix4f jointScratch = new OpenMatrix4f();
    private static final OpenMatrix4f partScratch = new OpenMatrix4f();
    private static final Vec4f POS4 = new Vec4f();
    private static final Vec4f NRM4 = new Vec4f();
    private static final Vec4f ACC4 = new Vec4f();
    private static final Vec4f TMP4 = new Vec4f();
    private static final org.joml.Vector3f NRM3 = new org.joml.Vector3f();
    private static final org.joml.Vector4f POS4J = new org.joml.Vector4f();

    private static OpenMatrix4f[] allocateScratch(int size) {
        OpenMatrix4f[] arr = new OpenMatrix4f[size];
        for (int i = 0; i < size; i++) {
            arr[i] = new OpenMatrix4f();
        }
        return arr;
    }

    /** Once per mesh + reason: why the CPU path was skipped (diagnostics, removable). */
    private static final Map<YSMMesh, String> CPU_SKIP_DIAG = new ConcurrentHashMap<>();

    private static volatile boolean CPU_SKIP_FIRST_LOGGED = false;

    private static void cpuSkipDiag(YSMMesh mesh, String reason) {
        String prev = CPU_SKIP_DIAG.put(mesh, reason);
        boolean changed = !reason.equals(prev);
        if (!CPU_SKIP_FIRST_LOGGED) {
            CPU_SKIP_FIRST_LOGGED = true;
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: CPU skinning path skipped its first draw: model={} reason={} "
                            + "(falling back; set ysm_ef_compat.diag=true for the full skip trace)",
                    mesh.getRuntimeModelId(), reason);
            return;
        }
        if (changed && com.ysmef.compat.YsmDiag.isEnabled()) {
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: [diag] CPU path skip: model={} reason={}", mesh.getRuntimeModelId(), reason);
        }
    }

    private static final Set<YSMMesh> CPU_ACTIVE_LOGGED = ConcurrentHashMap.newKeySet();
    private static boolean failureLogged = false;

    /**
     * F9: this path has no vertex-count cap. {@code YSMMesh} only applies its
     * 8192-vertex CPU-vs-compute split for meshes with an Epic Fight compute
     * setup; on a no-compute context (macOS GL 4.1, GLES 3.0, old desktop GPUs) -
     * or for the forced/last-resort variants - a model of any size is skinned
     * here, on the render thread. Changing the routing is not a fix: the
     * compute/EF paths are exactly what is unavailable in that configuration (and
     * the last-resort variant exists because EF's static pose array would
     * overflow), so the honest fix is a one-time warning with the expected cost.
     * The threshold is the same 8192-vertex split: a mesh above it would have
     * been kept off this path if a compute setup existed, and the documented CPU
     * budget is ~12,000 vertices/frame (docs/technical-reference.md:147).
     */
    private static final int LARGE_CPU_MESH_WARN_VERTICES = 8_192;
    /** Once per model id (survives mesh-instance rebuilds, like YSMMesh's own one-time logs). */
    private static final Set<String> LARGE_CPU_MESH_WARNED = ConcurrentHashMap.newKeySet();

    private static void warnOnceLargeCpuMesh(YSMMesh mesh, boolean guiPreview, int verticesPerFrame) {
        if (guiPreview || verticesPerFrame <= LARGE_CPU_MESH_WARN_VERTICES) {
            // GUI entity previews are a single-model pass where Epic Fight itself
            // disables its compute path, so the CPU path is the intended route.
            return;
        }
        String key = mesh.getRuntimeModelId() == null ? "n/a" : mesh.getRuntimeModelId();
        if (!LARGE_CPU_MESH_WARNED.add(key)) {
            return;
        }
        YSMEpicFightCompat.LOGGER.warn(
                "YSM-EF Compat: CPU skinning path is drawing up to {} vertices per frame for model '{}' - this "
                        + "path has no vertex-count limit. The per-model 8192-vertex CPU/compute split only bounds "
                        + "it while Epic Fight's compute setup is available; in this configuration (no compute "
                        + "shader, forced CPU rendering, or over Epic Fight's pose-array capacity) every vertex is "
                        + "skinned on the render thread (about {} position/normal transforms per frame at this "
                        + "size, scaling with each visible instance; the documented CPU budget is ~12000 "
                        + "vertices/frame). If frame time suffers, consider a GPU with compute shader support / "
                        + "enabling Epic Fight's compute path, or a lower-vertex model.",
                verticesPerFrame, key, verticesPerFrame * 2L);
    }

    private YsmCpuRenderPath() {}

    /**
     * Whether the user forced the CPU skinning path through the
     * "ysm_ef_compat.force_cpu_render" system property. With the flag set,
     * YSMMesh#drawWithPreferredPath skips Epic Fight's compute shader even
     * when it is available, so the CPU path can be exercised on capable
     * hardware (verification of the CPU fallback without a compute-less GPU).
     */
    public static boolean isForced() {
        return com.ysmef.compat.SystemFlags.enabled("ysm_ef_compat.force_cpu_render");
    }

    /** Once per mesh: confirm the CPU skinning path is drawing this model. */
    private static void logCpuActiveOnce(YSMMesh mesh, int writtenCount) {
        if (CPU_ACTIVE_LOGGED.add(mesh)) {
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: CPU skinning path active (CPU skin -> dynamic VBO -> cpu_skin shader): model='{}', {} parts, {} vertices drawn",
                    mesh.getRuntimeModelId(), mesh.getPartCount(), writtenCount);
        }
    }

    private static void logUnavailableOnce() {
        if (failureLogged) {
            return;
        }
        failureLogged = true;
        YSMEpicFightCompat.LOGGER.info(
                "YSM-EF Compat: CPU skinning path unavailable ({}), keeping Epic Fight's CPU skinning path",
                YsmCpuSkinShader.getCapabilityReason());
    }

    /**
     * Try to draw the mesh with the CPU skinning path. Returns true when the
     * draw happened; false lets the caller use Epic Fight's drawPosed.
     *
     * Invoked from the drawPosed mixin, i.e. whenever Epic Fight's render
     * pipeline is about to fall back to its CPU skinning shader for a
     * converted YSM mesh.
     */
    public static boolean tryRender(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                    int packedLight, float r, float g, float b, float a, int overlay,
                                    @Nullable Armature armature, @Nullable OpenMatrix4f[] poses) {
        return tryRender(mesh, poseStack, drawingFunction, packedLight, r, g, b, a, overlay,
                armature, poses, mesh.currentDrawPass());
    }

    public static boolean tryRender(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                    int packedLight, float r, float g, float b, float a, int overlay,
                                    @Nullable Armature armature, @Nullable OpenMatrix4f[] poses, DrawPass pass) {
        if (pass == null || !pass.allowsDirectMaterial()) return false;
        return tryRender(mesh, poseStack, drawingFunction, packedLight, r, g, b, a, overlay, armature, poses, false);
    }

    /**
     * Last-resort variant for meshes whose joint+part count exceeds Epic
     * Fight's static pose-array capacity (EpicFightSharedConstants.MAX_JOINTS):
     * every Epic Fight render path (compute shader, Iris compute shader and
     * even drawPosed) would overflow that array and crash the game, so this
     * path renders even while a shader pack is active. The custom program
     * bypasses the pack's shaders for the model - degraded visuals, but the
     * alternative is an ArrayIndexOutOfBoundsException crash.
     */
    public static boolean tryRenderLastResort(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                              int packedLight, float r, float g, float b, float a, int overlay,
                                              @Nullable Armature armature, @Nullable OpenMatrix4f[] poses, DrawPass pass) {
        if (pass == null || pass.kind() == com.ysmef.compat.model.RenderPathPolicy.Pass.CAPTURE
                || pass.kind() == com.ysmef.compat.model.RenderPathPolicy.Pass.OUTLINE) return false;
        return tryRender(mesh, poseStack, drawingFunction, packedLight, r, g, b, a, overlay, armature, poses, true);
    }

    private static boolean tryRender(YSMMesh mesh, PoseStack poseStack, Mesh.DrawingFunction drawingFunction,
                                     int packedLight, float r, float g, float b, float a, int overlay,
                                     @Nullable Armature armature, @Nullable OpenMatrix4f[] poses, boolean lastResort) {
        long t0 = com.ysmef.compat.YsmDiag.isEnabled() ? System.nanoTime() : 0L;
        // Real Camera vertex-catcher pass: the catcher only sees vertices
        // written into its own buffer; this path renders to the screen via
        // direct GL, so it must step aside and let Epic Fight's drawPosed
        // emit the vertices instead (otherwise the camera binding breaks
        // whenever a shader pack is NOT active).
        // The CPU path replicates NEW_ENTITY semantics (position/color/uv/overlay/
        // light/normal); other drawing functions write different vertex layouts.
        if (drawingFunction != Mesh.DrawingFunction.NEW_ENTITY) {
            cpuSkipDiag(mesh, "drawing-function-not-new-entity");
            return false;
        }
        if (poses == null) {
            cpuSkipDiag(mesh, "no-poses");
            return false;
        }
        boolean guiPreview = com.ysmef.compat.gpu.YsmGpuRenderPath.isGuiEntityProjection()
                || com.ysmef.compat.gpu.YsmGpuRenderPath.isYsmPreviewMode();
        if (com.ysmef.compat.gpu.YsmGpuRenderPath.shaderPackInUse() && !lastResort && !guiPreview) {
            // under a shader pack the custom program would bypass the pack's shaders.
            // GUI previews are the exception: they are not drawn by the pack's
            // entity shader at all, so this plain vertex-pipeline draw is the
            // correct (and only) way to render them - the Iris compute path
            // would produce nothing there.
            cpuSkipDiag(mesh, "shader-pack-in-use");
            return false;
        }
        if (lastResort && shadowPassActive()) {
            // see shadowPassActive(): wrong projection in the shadow map
            cpuSkipDiag(mesh, "shadow-pass");
            return false;
        }
        if (UNSUPPORTED.contains(mesh)) {
            cpuSkipDiag(mesh, "mesh-unsupported");
            return false;
        }
        ResourceLocation texture = mesh.getResolvedTexture();
        if (texture == null) {
            // no texture override: the vanilla render type's own texture must be
            // used, which only Epic Fight's drawPosed knows - step aside
            cpuSkipDiag(mesh, "no-resolved-texture");
            return false;
        }
        if (!YSMMeshLibrary.isTextureUploaded(texture)) {
            // its GL id is not ready yet: binding it would draw an untextured mesh
            cpuSkipDiag(mesh, "texture-not-uploaded");
            return false;
        }
        if (!YsmCpuSkinShader.isCapabilityAvailable()) {
            logUnavailableOnce();
            cpuSkipDiag(mesh, "capability-unavailable");
            return false;
        }
        if (!YsmCpuSkinShader.ensureCompiled()) {
            cpuSkipDiag(mesh, "shader-compile-failed");
            return false;
        }

        YsmCpuMesh cpu = getOrBuild(mesh);
        if (cpu == null) {
            cpuSkipDiag(mesh, "build-failed");
            return false;
        }
        // F9: make the unbounded no-compute CPU skinning cost visible once per
        // model (see warnOnceLargeCpuMesh). The render routing is deliberately
        // unchanged.
        warnOnceLargeCpuMesh(mesh, guiPreview, cpu.capacity);

        int writtenCount;
        try {
            writtenCount = fillVertexBuffer(cpu, mesh, armature, poses, poseStack);
        } catch (Throwable t) {
            // Matrix math failure must never break the entity render: fall back.
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: CPU skinning failed, falling back", t);
            return false;
        }
        if (writtenCount == 0) {
            // nothing visible this frame (all parts hidden): nothing to draw
            return true;
        }

        try {
            draw(cpu, mesh, texture, poseStack, packedLight, r, g, b, a, overlay, writtenCount);
        } catch (Throwable t) {
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: CPU skinning draw failed, falling back", t);
            return false;
        }

        logCpuActiveOnce(mesh, writtenCount);
        com.ysmef.compat.YsmDiag.addNanos(com.ysmef.compat.YsmDiag.SLOT_CPU_PATH, System.nanoTime() - t0);
        return true;
    }

    /**
     * Skin every visible vertex on the CPU into the mesh's accumulation buffer.
     *
     * The math is the exact CPU equivalent of Epic Fight's compute shader and
     * of the GPU path's vertex shader: for every affecting joint j of a vertex,
     * skinning matrix M = (pose_j x toOrigin_j) x partDelta, then
     * pos' = sum_j weight_j x (M x bindPos), nrm' = normalize(sum_j weight_j x (M x bindNrm)).
     * The poseStack (entity orientation + camera-relative translation) and its
     * normal matrix are then applied on the CPU - the same contract Epic
     * Fight's drawPosed uses - so the uploaded vertices are CAMERA-space and
     * {@link #draw} only applies the plain RenderSystem proj/modelView, exactly
     * like the vanilla entity shader. This keeps the path working in GUI
     * previews and for render chains whose poseStack does not carry the
     * entity-camera translation (e.g. Touhou Little Maid), where the GPU path's
     * u_proj reconstruction cannot engage.
     *
     * @return the number of vertices written
     */
    private static int fillVertexBuffer(YsmCpuMesh cpu, YSMMesh mesh, @Nullable Armature armature,
                                        OpenMatrix4f[] poses, PoseStack poseStack) {
        int jointCount = poses.length;
        if (jointCount > TOTAL.length) {
            TOTAL = allocateScratch(Math.max(jointCount, TOTAL.length * 2));
        }
        OpenMatrix4f[] total = TOTAL;
        OpenMatrix4f[] toOrigin = toOriginOf(armature, jointCount);
        for (int j = 0; j < jointCount; j++) {
            total[j].load(poses[j]);
            total[j].mulBack(toOrigin[j]);
        }

        float[] positions = mesh.positions();
        float[] normals = mesh.normals();
        float[] uvs = mesh.uvs();
        int[] jointCounts = mesh.affectingJointCounts();
        int[][] jointIndices = mesh.affectingJointIndices();
        int[][] weightIndices = mesh.affectingWeightIndices();
        float[] weights = mesh.weights();

        Matrix4f pose = poseStack.last().pose();
        Matrix3f normalMat = poseStack.last().normal();

        ByteBuffer buf = cpu.cpuBuffer;
        buf.clear();

        int partIdx = 0;
        for (SkinnedMeshPart part : mesh.getAllParts()) {
            if (part.isHidden()) {
                partIdx++;
                continue;
            }
            OpenMatrix4f delta = mesh.getPartTransform(partIdx);
            if (tryPrecomputePartMatrix(part, jointCounts, jointIndices, weightIndices, weights,
                    total, jointCount, delta, partScratch)) {
                // Rigid single-joint part: the final skinning matrix is constant
                // for the whole part - one inline transform per vertex.
                for (VertexBuilder vb : part.getVertices()) {
                    skinVertexRigid(buf, vb, positions, normals, uvs, partScratch, pose, normalMat);
                }
            } else {
                // Multi-joint or partially corrupt part: per-vertex weighted loop.
                for (VertexBuilder vb : part.getVertices()) {
                    skinVertexWeighted(buf, vb, positions, normals, uvs, jointCounts, jointIndices, weightIndices,
                            weights, total, jointCount, delta, pose, normalMat);
                }
            }
            partIdx++;
        }
        buf.flip();
        return buf.limit() / YsmCpuMesh.VERTEX_STRIDE;
    }

    /**
     * Precompute the per-part skinning matrix (pose_j x toOrigin_j x partDelta)
     * when every vertex of the part is rigidly bound to the SAME joint with
     * weight ~1 - the layout the converted YSM meshes always use. Returns false
     * when the part needs the per-vertex weighted path.
     */
    private static boolean tryPrecomputePartMatrix(SkinnedMeshPart part, int[] jointCounts, int[][] jointIndices,
                                                   int[][] weightIndices, float[] weights, OpenMatrix4f[] total,
                                                   int jointCount, @Nullable OpenMatrix4f delta,
                                                   OpenMatrix4f out) {
        int joint = -1;
        for (VertexBuilder vb : part.getVertices()) {
            int posIdx = vb.position;
            if (posIdx >= jointCounts.length || posIdx >= jointIndices.length || posIdx >= weightIndices.length
                    || jointCounts[posIdx] != 1 || jointIndices[posIdx].length < 1 || weightIndices[posIdx].length < 1) {
                return false;
            }
            int j = jointIndices[posIdx][0];
            int wi = weightIndices[posIdx][0];
            float w = wi < weights.length ? weights[wi] : 0.0F;
            if (j < 0 || j >= jointCount || w < 0.999f) {
                return false;
            }
            if (joint < 0) {
                joint = j;
            } else if (joint != j) {
                return false;
            }
        }
        if (joint < 0) {
            // empty part (the converted meshes carry empty base parts like
            // head/torso): nothing to skin, let the vertex loop do nothing
            return false;
        }
        out.load(total[joint]);
        if (delta != null) {
            out.mulBack(delta);
        }
        return true;
    }

    /**
     * Skin one rigidly-bound vertex with the precomputed part matrix and append
     * it (pos 3f, uv 2f, packed normal) to the buffer. The transform is inlined
     * with the OpenMatrix4f row-vector storage convention (same formula as
     * OpenMatrix4f.transform) - the hot path for every vertex of a converted
     * YSM mesh.
     */
    private static void skinVertexRigid(ByteBuffer buf, VertexBuilder vb, float[] positions, float[] normals,
                                        float[] uvs, OpenMatrix4f m, Matrix4f pose, Matrix3f normalMat) {
        int posIdx = vb.position;
        int normIdx = vb.normal;
        int uvIdx = vb.uv;

        if (posIdx * 3 + 2 >= positions.length || normIdx * 3 + 2 >= normals.length
                || uvIdx * 2 + 1 >= uvs.length) {
            // Corrupt index triple: drop only this vertex (the rest of the model
            // keeps rendering; Epic Fight's CPU path would crash or draw garbage).
            return;
        }

        float x0 = positions[posIdx * 3];
        float y0 = positions[posIdx * 3 + 1];
        float z0 = positions[posIdx * 3 + 2];
        float px = m.m00 * x0 + m.m10 * y0 + m.m20 * z0 + m.m30;
        float py = m.m01 * x0 + m.m11 * y0 + m.m21 * z0 + m.m31;
        float pz = m.m02 * x0 + m.m12 * y0 + m.m22 * z0 + m.m32;

        float nx0 = normals[normIdx * 3];
        float ny0 = normals[normIdx * 3 + 1];
        float nz0 = normals[normIdx * 3 + 2];
        // w = 0: the translation row drops out
        float nx = m.m00 * nx0 + m.m10 * ny0 + m.m20 * nz0;
        float ny = m.m01 * nx0 + m.m11 * ny0 + m.m21 * nz0;
        float nz = m.m02 * nx0 + m.m12 * ny0 + m.m22 * nz0;

        if (Float.isNaN(px) || Float.isNaN(py) || Float.isNaN(pz)
                || Float.isNaN(nx) || Float.isNaN(ny) || Float.isNaN(nz)) {
            // A NaN part transform would make this whole part vanish on every
            // render path; drop the vertex to keep the frame stable.
            return;
        }

        // Apply the poseStack on the CPU (same contract as Epic Fight's drawPosed:
        // the vertex arrives at the shader in camera space, so the shader only
        // applies the plain RenderSystem proj/modelView like the vanilla entity
        // shader does).
        POS4J.set(px, py, pz, 1.0F);
        POS4J.mul(pose);
        NRM3.set(nx, ny, nz);
        NRM3.mul(normalMat);

        float nlen = NRM3.x * NRM3.x + NRM3.y * NRM3.y + NRM3.z * NRM3.z;
        float inv = nlen > 1.0e-12F ? (float) (1.0 / Math.sqrt(nlen)) : 0.0F;

        buf.putFloat(POS4J.x);
        buf.putFloat(POS4J.y);
        buf.putFloat(POS4J.z);
        buf.putFloat(uvs[uvIdx * 2]);
        buf.putFloat(uvs[uvIdx * 2 + 1]);
        buf.putInt(packNormal(NRM3.x * inv, NRM3.y * inv, NRM3.z * inv));
    }

    /** Skin one multi-joint vertex with the general weighted loop and append it to the buffer. */
    private static void skinVertexWeighted(ByteBuffer buf, VertexBuilder vb, float[] positions, float[] normals,
                                           float[] uvs, int[] jointCounts, int[][] jointIndices, int[][] weightIndices,
                                           float[] weights, OpenMatrix4f[] total, int jointCount,
                                           @Nullable OpenMatrix4f delta, Matrix4f pose, Matrix3f normalMat) {
        int posIdx = vb.position;
        int normIdx = vb.normal;
        int uvIdx = vb.uv;

        if (posIdx * 3 + 2 >= positions.length || normIdx * 3 + 2 >= normals.length
                || uvIdx * 2 + 1 >= uvs.length || posIdx >= jointCounts.length
                || posIdx >= jointIndices.length || posIdx >= weightIndices.length) {
            // Corrupt index triple: drop only this vertex (the rest of the model
            // keeps rendering; Epic Fight's CPU path would crash or draw garbage).
            return;
        }

        POS4.set(positions[posIdx * 3], positions[posIdx * 3 + 1], positions[posIdx * 3 + 2], 1.0F);
        ACC4.set(0.0F, 0.0F, 0.0F, 0.0F);

        int count = jointCounts[posIdx];
        int[] joints = jointIndices[posIdx];
        int[] weightIdx = weightIndices[posIdx];
        float totalWeight = 0.0F;
        for (int i = 0; i < count && i < joints.length && i < weightIdx.length; i++) {
            int jointIndex = joints[i];
            if (jointIndex < 0 || jointIndex >= jointCount) {
                // Out-of-range joint: the compute shader reads zero for OOB entries;
                // contribute nothing instead of crashing like the CPU path would.
                continue;
            }
            float weight = weightIdx[i] < weights.length ? weights[weightIdx[i]] : 0.0F;
            if (weight <= 0.0F) {
                continue;
            }
            jointScratch.load(total[jointIndex]);
            if (delta != null) {
                jointScratch.mulBack(delta);
            }
            OpenMatrix4f.transform(jointScratch, POS4, TMP4);
            ACC4.x += TMP4.x * weight;
            ACC4.y += TMP4.y * weight;
            ACC4.z += TMP4.z * weight;
            ACC4.w += TMP4.w * weight;
            totalWeight += weight;
        }
        if (totalWeight <= 0.0F) {
            // No contributing joint (all weights zero): skip the vertex instead of
            // writing it at the model origin (which renders as a visible spike).
            return;
        }

        float px = ACC4.x;
        float py = ACC4.y;
        float pz = ACC4.z;

        // normal: same weighted transform with w = 0 (translation drops out)
        NRM4.set(normals[normIdx * 3], normals[normIdx * 3 + 1], normals[normIdx * 3 + 2], 0.0F);
        ACC4.set(0.0F, 0.0F, 0.0F, 0.0F);
        for (int i = 0; i < count && i < joints.length && i < weightIdx.length; i++) {
            int jointIndex = joints[i];
            if (jointIndex < 0 || jointIndex >= jointCount) {
                continue;
            }
            float weight = weightIdx[i] < weights.length ? weights[weightIdx[i]] : 0.0F;
            if (weight <= 0.0F) {
                continue;
            }
            jointScratch.load(total[jointIndex]);
            if (delta != null) {
                jointScratch.mulBack(delta);
            }
            OpenMatrix4f.transform(jointScratch, NRM4, TMP4);
            ACC4.x += TMP4.x * weight;
            ACC4.y += TMP4.y * weight;
            ACC4.z += TMP4.z * weight;
        }

        float nx = ACC4.x;
        float ny = ACC4.y;
        float nz = ACC4.z;

        if (Float.isNaN(px) || Float.isNaN(py) || Float.isNaN(pz)
                || Float.isNaN(nx) || Float.isNaN(ny) || Float.isNaN(nz)) {
            // A NaN part transform would make this whole part vanish on every
            // render path; drop the vertex to keep the frame stable.
            return;
        }

        // Apply the poseStack on the CPU (same contract as Epic Fight's drawPosed:
        // the vertex arrives at the shader in camera space, so the shader only
        // applies the plain RenderSystem proj/modelView like the vanilla entity
        // shader does).
        POS4J.set(px, py, pz, 1.0F);
        POS4J.mul(pose);
        NRM3.set(nx, ny, nz);
        NRM3.mul(normalMat);

        float nlen = NRM3.x * NRM3.x + NRM3.y * NRM3.y + NRM3.z * NRM3.z;
        float inv = nlen > 1.0e-12F ? (float) (1.0 / Math.sqrt(nlen)) : 0.0F;

        buf.putFloat(POS4J.x);
        buf.putFloat(POS4J.y);
        buf.putFloat(POS4J.z);
        buf.putFloat(uvs[uvIdx * 2]);
        buf.putFloat(uvs[uvIdx * 2 + 1]);
        buf.putInt(packNormal(NRM3.x * inv, NRM3.y * inv, NRM3.z * inv));
    }

    /** Pack a normal into the GL_INT_2_10_10_10_REV layout (single shared implementation). */
    static int packNormal(float x, float y, float z) {
        return com.ysmef.compat.gpu.GlRenderState.packNormal(x, y, z);
    }

    /**
     * Upload the skinned vertices and issue the draw calls. Mirrors
     * YsmGpuRenderPath#tryRender's GL state section exactly (texture units,
     * fog/light uniforms, alpha modes, translucent second pass).
     */
    private static void draw(YsmCpuMesh cpu, YSMMesh mesh, ResourceLocation texture, PoseStack poseStack,
                             int packedLight, float r, float g, float b, float a, int overlay, int writtenCount) {
        // The vertices were poseStack-transformed on the CPU (camera space), so
        // the shader applies exactly the uniforms the vanilla entity shader
        // receives: proj, modelView (camera), inverse view rotation.
        RenderSystem.getProjectionMatrix().get(projScratch);
        RenderSystem.getModelViewMatrix().get(mvScratch);
        RenderSystem.getInverseViewRotationMatrix().get(ivrScratch);

        com.ysmef.compat.gpu.GlRenderState.Snapshot glState =
                com.ysmef.compat.gpu.GlRenderState.capture();
        RenderSystem.disableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();

        Minecraft mc = Minecraft.getInstance();
        boolean lightLayerOn = false;
        try {
            AbstractTexture modelTex = mc.getTextureManager().getTexture(texture);
            if (modelTex == null) {
                throw new IllegalStateException("texture not registered: " + texture);
            }
            int modelTexId = modelTex.getId();

            GlStateManager._activeTexture(GL13.GL_TEXTURE0 + 2);
            mc.gameRenderer.lightTexture().turnOnLightLayer();
            lightLayerOn = true;

            GlStateManager._activeTexture(GL13.GL_TEXTURE0 + 1);
            mc.gameRenderer.overlayTexture().setupOverlayColor();
            // the overlay texture has no getter; it is what setupOverlayColor bound to unit 1
            GlStateManager._bindTexture(RenderSystem.getShaderTexture(1));

            GlStateManager._activeTexture(GL13.GL_TEXTURE0);
            GlStateManager._bindTexture(modelTexId);

            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, cpu.vbo);
            // Orphaning: re-allocate the storage with no data pointer before the
            // subdata. The GL server keeps the previous storage alive for draws
            // still in flight (an earlier player's draw of this shared VBO), while
            // this player's vertices go into fresh storage - otherwise the
            // glBufferSubData could race the asynchronous draw on weak drivers.
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) cpu.capacity * YsmCpuMesh.VERTEX_STRIDE,
                    GL15.GL_STREAM_DRAW);
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, cpu.cpuBuffer);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

            float fogStart = RenderSystem.getShaderFogStart();
            float fogEnd = RenderSystem.getShaderFogEnd();
            float[] fogColor = RenderSystem.getShaderFogColor();
            int fogShape = RenderSystem.getShaderFogShape().getIndex();

            GlStateManager._glUseProgram(YsmCpuSkinShader.program());
            if (YsmCpuSkinShader.locProj() >= 0) {
                GL20.glUniformMatrix4fv(YsmCpuSkinShader.locProj(), false, projScratch);
            }
            if (YsmCpuSkinShader.locMv() >= 0) {
                GL20.glUniformMatrix4fv(YsmCpuSkinShader.locMv(), false, mvScratch);
            }
            if (YsmCpuSkinShader.locIvr() >= 0) {
                GL20.glUniformMatrix3fv(YsmCpuSkinShader.locIvr(), false, ivrScratch);
            }
            if (YsmCpuSkinShader.locColor() >= 0) {
                GL20.glUniform4f(YsmCpuSkinShader.locColor(), r, g, b, a);
            }
            if (YsmCpuSkinShader.locOverlay() >= 0) {
                GL20.glUniform1i(YsmCpuSkinShader.locOverlay(), overlay);
            }
            if (YsmCpuSkinShader.locFogStart() >= 0) {
                GL20.glUniform1f(YsmCpuSkinShader.locFogStart(), fogStart);
            }
            if (YsmCpuSkinShader.locFogEnd() >= 0) {
                GL20.glUniform1f(YsmCpuSkinShader.locFogEnd(), fogEnd);
            }
            if (YsmCpuSkinShader.locFogColor() >= 0) {
                GL20.glUniform4f(YsmCpuSkinShader.locFogColor(), fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
            }
            if (YsmCpuSkinShader.locFogShape() >= 0) {
                GL20.glUniform1i(YsmCpuSkinShader.locFogShape(), fogShape);
            }
            refreshLights();
            if (YsmCpuSkinShader.locLight0() >= 0) {
                GL20.glUniform3f(YsmCpuSkinShader.locLight0(), currentLights[0].x, currentLights[0].y, currentLights[0].z);
            }
            if (YsmCpuSkinShader.locLight1() >= 0) {
                GL20.glUniform3f(YsmCpuSkinShader.locLight1(), currentLights[1].x, currentLights[1].y, currentLights[1].z);
            }
            if (YsmCpuSkinShader.locPackedLight() >= 0) {
                GL20.glUniform1i(YsmCpuSkinShader.locPackedLight(), packedLight);
            }

            GlStateManager._glBindVertexArray(cpu.vao);
            boolean translucent = YSMMeshLibrary.isTranslucentTexture(texture);
            if (YsmCpuSkinShader.locAlphaMode() >= 0) {
                GL20.glUniform1i(YsmCpuSkinShader.locAlphaMode(), 1);
            }
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, writtenCount);

            if (translucent) {
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                // vanilla translucent semantics: the blended pass must not write
                // depth (otherwise it occludes entities behind it); restored after
                RenderSystem.depthMask(false);
                if (YsmCpuSkinShader.locAlphaMode() >= 0) {
                    GL20.glUniform1i(YsmCpuSkinShader.locAlphaMode(), 2);
                }
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, writtenCount);
                RenderSystem.depthMask(true);
                RenderSystem.disableBlend();
            }
        } finally {
            try {
                GlStateManager._glUseProgram(0);
            } catch (Throwable ignored) {
            }
            try {
                BufferUploader.invalidate();
            } catch (Throwable ignored) {
            }
            try {
                GlStateManager._glBindVertexArray(0);
            } catch (Throwable ignored) {
            }
            try {
                GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            } catch (Throwable ignored) {
            }
            try {
                // restore the GL state this path changed (cull/blend/depth-test/depth-mask)
                com.ysmef.compat.gpu.GlRenderState.restore(glState);
            } catch (Throwable ignored) {
            }
            if (lightLayerOn) {
                try {
                    mc.gameRenderer.lightTexture().turnOffLightLayer();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Gates shared with YsmGpuRenderPath (shader-pack detection lives there)
    // ------------------------------------------------------------------

    private static void refreshLights() {
        Vector3f[] arr = RenderSystemAccessorMixin.ysmef$getShaderLightDirections();
        currentLights[0] = (arr != null && arr.length > 0 && arr[0] != null)
                ? arr[0] : new Vector3f(0.2f, 1.0f, -0.7f).normalize();
        currentLights[1] = (arr != null && arr.length > 1 && arr[1] != null)
                ? arr[1] : new Vector3f(-0.2f, 1.0f, 0.7f).normalize();
    }

    /** Oculus/Iris shadow-pass state query (reflective: no hard dependency on Oculus). */
    private static final Class<?> SHADOW_STATE_CLASS = findShadowStateClass();
    private static final Method SHADOW_ACTIVE_METHOD = findShadowActiveMethod();

    private static Class<?> findShadowStateClass() {
        try {
            return Class.forName("net.irisshaders.iris.shadows.ShadowRenderingState");
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method findShadowActiveMethod() {
        try {
            return SHADOW_STATE_CLASS == null ? null
                    : SHADOW_STATE_CLASS.getMethod("areShadowsCurrentlyBeingRendered");
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Whether Oculus/Iris is currently rendering the shadow pass. Only queried
     * on the last-resort path: the pack's own programs receive the shadow
     * matrices through Iris-managed uniforms, but this path's custom program
     * reads plain RenderSystem state, and RenderSystem's model-view matrix
     * still carries the PLAYER camera rotation during the shadow pass. A
     * last-resort draw would therefore be projected wrongly into the shadow map
     * (garbage shadow blobs), so the draw is skipped there - the over-capacity
     * model simply casts no shadow while the main-pass render is unaffected.
     */
    private static boolean shadowPassActive() {
        try {
            return SHADOW_ACTIVE_METHOD != null
                    && Boolean.TRUE.equals(SHADOW_ACTIVE_METHOD.invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Resources
    // ------------------------------------------------------------------

    private static OpenMatrix4f[] toOriginOf(@Nullable Armature armature, int jointCount) {
        // Render-thread only, no lock: see the field comment on TO_ORIGIN_CACHE.
        OpenMatrix4f[] cached = TO_ORIGIN_CACHE.get(armature);
        Integer cachedLen = POSE_LENGTH_CACHE.get(armature);
        if (cached != null && cachedLen != null && cachedLen == jointCount) {
            return cached;
        }
        OpenMatrix4f[] toOrigin = new OpenMatrix4f[jointCount];
        for (int j = 0; j < jointCount; j++) {
            if (armature != null) {
                Joint joint = armature.searchJointById(j);
                toOrigin[j] = joint != null ? joint.getToOrigin() : OpenMatrix4f.IDENTITY;
            } else {
                // armature-less drawPosed callers: no origin correction
                toOrigin[j] = OpenMatrix4f.IDENTITY;
            }
        }
        TO_ORIGIN_CACHE.put(armature, toOrigin);
        POSE_LENGTH_CACHE.put(armature, jointCount);
        return toOrigin;
    }

    private static YsmCpuMesh getOrBuild(YSMMesh mesh) {
        // Render-thread only, no lock: build and dispose both run on the render
        // thread, so the single-threaded check-build-store below cannot race.
        YsmCpuMesh existing = CPU_MESHES.get(mesh);
        if (existing != null) {
            return existing;
        }
        YsmCpuMesh built;
        try {
            List<List<VertexBuilder>> partVertices = new ArrayList<>();
            for (SkinnedMeshPart part : mesh.getAllParts()) {
                partVertices.add(part.getVertices());
            }
            built = YsmCpuMesh.build(partVertices);
        } catch (Throwable t) {
            YSMEpicFightCompat.LOGGER.warn(
                    "YSM-EF Compat: CPU mesh upload failed for '{}', using Epic Fight's CPU skinning path",
                    mesh.getRuntimeModelId(), t);
            built = null;
        }
        if (built != null) {
            CPU_MESHES.put(mesh, built);
        } else {
            UNSUPPORTED.add(mesh);
        }
        return built;
    }

    /** Free the CPU-path resources of one mesh (eviction / reload). Must run on the render thread. */
    public static void disposeMesh(YSMMesh mesh) {
        YsmCpuMesh cpu = CPU_MESHES.remove(mesh);
        if (cpu != null) {
            cpu.dispose();
        }
        UNSUPPORTED.remove(mesh);
        CPU_SKIP_DIAG.remove(mesh);
        CPU_ACTIVE_LOGGED.remove(mesh);
    }

    /** Free every CPU-path mesh and per-armature cache (resource reload). Must run on the render thread. */
    public static void disposeAll() {
        for (YsmCpuMesh cpu : CPU_MESHES.values()) {
            try {
                cpu.dispose();
            } catch (Throwable ignored) {
            }
        }
        CPU_MESHES.clear();
        UNSUPPORTED.clear();
        CPU_SKIP_DIAG.clear();
        CPU_ACTIVE_LOGGED.clear();
        TO_ORIGIN_CACHE.clear();
        POSE_LENGTH_CACHE.clear();
    }
}
