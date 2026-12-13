package com.ysmef.compat.gpu;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.ysmef.compat.model.YSMMesh;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;
import org.lwjgl.system.MemoryUtil;
import yesman.epicfight.api.client.model.SkinnedMesh.SkinnedMeshPart;
import yesman.epicfight.api.client.model.VertexBuilder;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * GPU-side resources of one converted YSM-EF mesh (ported from ModernYSM's
 * GpuMesh/GpuMeshBuilder, adapted to Epic Fight's SkinnedMesh data model):
 *
 * - a static VBO with a 32-byte rigid layout or a 52-byte painted layout.
 *   Each vertex supplies its own joint indices, even within a single part.
 * - a dynamic bone SSBO with 144-byte BoneData entries: the joint matrices
 *   (poses x toOrigin, indices 0..jointCount-1) followed by the per-part YSM
 *   bind-space deltas (indices jointCount..), refilled every frame. The vertex
 *   shader combines them per vertex (joint x delta), exactly like Epic Fight's
 *   compute shader does.
 *
 * The mesh is drawn with a single glDrawArrays over all elements; hidden parts
 * are moved offscreen by the vertex shader (BoneData.isHidden).
 */
public final class YsmGpuMesh {

    /** Bytes per vertex: pos3f + uv2f + normal(2_10_10_10) + boneId(ushort) + partId(ushort) + cullable(byte) + pad. */
    static final int VERTEX_STRIDE = 32;
    static final int PAINTED_STRIDE = 52;
    /** Bytes per bone entry: mat4 transform + mat4 normal + packedLight + isHidden + pad0 + pad1. */
    static final int BONE_STRIDE = 144;

    public final int vao;
    public final int vbo;
    public final int boneSsbo;
    public final int vertexCount;
    /** Number of SSBO entries: armature joints + mesh parts. */
    public final int boneCount;
    public final ByteBuffer perFrameBoneBuffer;

    /**
     * Cached SSBO section for the mesh parts (indices jointCount..). In Epic
     * Fight battle mode the parts carry no runtime transforms (all identity
     * deltas) and their hidden flags are static, so this section is uploaded to
     * the GPU only once and only the joint matrices change per frame. Outside
     * battle mode the section is re-uploaded when any part's transform or
     * hidden flag changes - including a transform fading back to identity
     * (cachedPartIdentity), so a finished animation cannot freeze the GPU on
     * its last non-identity delta.
     */
    private final ByteBuffer partSectionCache;
    private final boolean[] cachedPartHidden;
    /** Whether the part entry last uploaded to the SSBO was an identity transform. */
    private final boolean[] cachedPartIdentity;
    private boolean partSectionValid = false;

    private boolean disposed = false;

    private YsmGpuMesh(int vao, int vbo, int boneSsbo, int vertexCount, int boneCount,
                       int partCount, ByteBuffer perFrameBoneBuffer) {
        this.vao = vao;
        this.vbo = vbo;
        this.boneSsbo = boneSsbo;
        this.vertexCount = vertexCount;
        this.boneCount = boneCount;
        this.perFrameBoneBuffer = perFrameBoneBuffer;
        this.partSectionCache = MemoryUtil.memAlloc(partCount * BONE_STRIDE).order(ByteOrder.nativeOrder());
        this.cachedPartHidden = new boolean[partCount];
        this.cachedPartIdentity = new boolean[partCount];
        java.util.Arrays.fill(this.cachedPartIdentity, true);
    }

    public ByteBuffer partSectionCache() {
        return partSectionCache;
    }

    public boolean[] cachedPartHidden() {
        return cachedPartHidden;
    }

    public boolean[] cachedPartIdentity() {
        return cachedPartIdentity;
    }

    public boolean partSectionValid() {
        return partSectionValid;
    }

    public void markPartSectionValid() {
        this.partSectionValid = true;
    }

    /**
     * Build the GPU resources of a mesh on the render thread. Returns null when
     * the mesh cannot be uploaded (unsupported vertex data, no geometry) - the
     * caller then keeps using Epic Fight's compute-shader path.
     *
     * @param jointCount number of armature joints (poses.length of the first draw)
     */
    static YsmGpuMesh build(YSMMesh mesh, int jointCount) {
        RenderSystem.assertOnRenderThread();

        float[] positions = mesh.positions();
        float[] normals = mesh.normals();
        float[] uvs = mesh.uvs();
        int[] jointCounts = mesh.affectingJointCounts();
        int[][] jointIndices = mesh.affectingJointIndices();
        int[][] weightIndices = mesh.affectingWeightIndices();
        float[] weights = mesh.weights();

        int partCount = mesh.getPartCount();
        if (partCount > 65536) return null;
        int stride = VERTEX_STRIDE;
        int totalVertices = 0;
        int partIdx = 0;
        for (SkinnedMeshPart part : mesh.getAllParts()) {
            if (partIdx >= partCount) {
                return null;
            }
            for (VertexBuilder vb : part.getVertices()) {
                int index = vb.position;
                if (index < 0 || index >= jointCounts.length || index >= jointIndices.length
                        || index >= weightIndices.length || index >= positions.length / 3
                        || vb.normal < 0 || vb.normal >= normals.length / 3
                        || vb.uv < 0 || vb.uv >= uvs.length / 2
                        || !validSkin(jointCounts[index], jointIndices[index], weightIndices[index], weights, jointCount)) {
                    return null;
                }
                if (jointCounts[index] > 1) stride = PAINTED_STRIDE;
                totalVertices++;
            }
            partIdx++;
        }
        if (totalVertices == 0 || partCount == 0) {
            return null;
        }

        ByteBuffer vertexBuf = MemoryUtil.memAlloc(totalVertices * stride).order(ByteOrder.nativeOrder());
        try {
            partIdx = 0;
            for (SkinnedMeshPart part : mesh.getAllParts()) {
                for (VertexBuilder vb : part.getVertices()) {
                    int p = vb.position * 3;
                    int n = vb.normal * 3;
                    int u = vb.uv * 2;
                    vertexBuf.putFloat(positions[p]);
                    vertexBuf.putFloat(positions[p + 1]);
                    vertexBuf.putFloat(positions[p + 2]);
                    vertexBuf.putFloat(uvs[u]);
                    vertexBuf.putFloat(uvs[u + 1]);
                    vertexBuf.putInt(packNormal(normals[n], normals[n + 1], normals[n + 2]));
                    putSkin(vertexBuf, partIdx, jointCounts[vb.position], jointIndices[vb.position],
                            weightIndices[vb.position], weights, stride);
                }
                partIdx++;
            }
            if (vertexBuf.position() != totalVertices * stride) {
                // layout regression guard: the attribute stride must match the written bytes
                return null;
            }
            vertexBuf.flip();

            int vao = GL30.glGenVertexArrays();
            int vbo = GlStateManager._glGenBuffers();
            int boneSsbo = GlStateManager._glGenBuffers();

            GL30.glBindVertexArray(vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertexBuf, GL15.GL_STATIC_DRAW);

            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 3, GL15.GL_FLOAT, false, stride, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glVertexAttribPointer(1, 2, GL15.GL_FLOAT, false, stride, 12L);
            GL20.glEnableVertexAttribArray(2);
            GL20.glVertexAttribPointer(2, 4, GL33.GL_INT_2_10_10_10_REV, true, stride, 20L);
            GL20.glEnableVertexAttribArray(3);
            GL30.glVertexAttribIPointer(3, 1, GL11.GL_UNSIGNED_SHORT, stride, 24L);
            GL20.glEnableVertexAttribArray(4);
            GL30.glVertexAttribIPointer(4, 1, GL11.GL_UNSIGNED_SHORT, stride, 26L);
            GL20.glEnableVertexAttribArray(5);
            GL20.glVertexAttribPointer(5, 1, GL11.GL_UNSIGNED_BYTE, false, stride, 28L);

            GL20.glEnableVertexAttribArray(6);
            GL30.glVertexAttribIPointer(6, 1, GL11.GL_UNSIGNED_BYTE, stride, 29L);
            if (stride == PAINTED_STRIDE) {
                GL20.glEnableVertexAttribArray(7);
                GL30.glVertexAttribIPointer(7, 3, GL11.GL_UNSIGNED_SHORT, stride, 30L);
                GL20.glEnableVertexAttribArray(8);
                GL20.glVertexAttribPointer(8, 4, GL11.GL_FLOAT, false, stride, 36L);
            }
            GL30.glBindVertexArray(0);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

            GlStateManager._glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, boneSsbo);
            GL43.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) (jointCount + partCount) * BONE_STRIDE, GL15.GL_DYNAMIC_DRAW);
            GlStateManager._glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);

            return new YsmGpuMesh(vao, vbo, boneSsbo, totalVertices, jointCount + partCount, partCount,
                    MemoryUtil.memAlloc((jointCount + partCount) * BONE_STRIDE).order(ByteOrder.nativeOrder()));
        } finally {
            MemoryUtil.memFree(vertexBuf);
        }
    }

    static boolean validSkin(int count, int[] joints, int[] indices, float[] weights, int jointCount) {
        if (count < 1 || count > 4 || joints == null || indices == null
                || joints.length < count || indices.length < count) return false;
        float sum = 0;
        for (int i = 0; i < count; i++) {
            if (joints[i] < 0 || joints[i] >= jointCount || joints[i] > 0xffff
                    || indices[i] < 0 || indices[i] >= weights.length) return false;
            float w = weights[indices[i]];
            if (!Float.isFinite(w) || w < 0) return false;
            sum += w;
        }
        return Math.abs(1 - sum) < 1e-5f;
    }

    static void putSkin(ByteBuffer out, int part, int count, int[] joints, int[] indices, float[] weights, int stride) {
        out.putShort((short) joints[0]).putShort((short) part).put((byte) 0).put((byte) count);
        if (stride == PAINTED_STRIDE) {
            for (int i = 1; i < 4; i++) out.putShort((short) (i < count ? joints[i] : 0));
            for (int i = 0; i < 4; i++) out.putFloat(i < count ? weights[indices[i]] : 0f);
        } else {
            out.putShort((short) 0);
        }
    }

    /** Pack a normal into the GL_INT_2_10_10_10_REV layout (single shared implementation). */
    static int packNormal(float x, float y, float z) {
        return GlRenderState.packNormal(x, y, z);
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        GlStateManager._glDeleteBuffers(vbo);
        GlStateManager._glDeleteBuffers(boneSsbo);
        GL30.glDeleteVertexArrays(vao);
        MemoryUtil.memFree(perFrameBoneBuffer);
        MemoryUtil.memFree(partSectionCache);
    }
}
