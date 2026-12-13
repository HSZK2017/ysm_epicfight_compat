package com.ysmef.compat.cpu;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.client.model.VertexBuilder;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Executes the production vertex writers against independently calculated positions/normals. */
class YsmCpuSkinningTest {
    private static final VertexBuilder VERTEX = new VertexBuilder(0, 0, 0);

    @Test
    void rigidSkinningWritesCameraSpacePositionsUvsAndNormalizedNormals() throws Exception {
        ByteBuffer out = buffer();
        Matrix4f skin = new Matrix4f().translate(4, 5, 6)
                .rotateZ((float) (Math.PI / 2)).scale(2, 3, 4);
        Matrix4f pose = new Matrix4f().translate(0.5F, -0.5F, 1)
                .rotateY((float) (Math.PI / 2));
        rigid(out, new float[]{1, 2, 3}, new float[]{0, 2, 0}, open(skin), pose,
                new Matrix3f().rotateY((float) (Math.PI / 2)));
        // (1,2,3) -> (2,6,12) -> (-6,2,12) -> (-2,7,18) -> (18.5,6.5,3).
        assertVertex(out, 18.5F, 6.5F, 3, 0, 0, 1);
    }

    @Test
    void weightedSkinningAppliesThePartDeltaBeforeBothJointTransforms() throws Exception {
        ByteBuffer out = buffer();
        OpenMatrix4f[] joints = {open(new Matrix4f().translate(2, 0, 0)),
                open(new Matrix4f().translate(0, 4, 0).rotateZ((float) (Math.PI / 2)))};
        weighted(out, new float[]{1, 0, 0}, new float[]{1, 0, 0},
                new int[]{0, 1}, new float[]{0.25F, 0.75F}, joints,
                open(new Matrix4f().translate(0, 1, 0)), new Matrix4f().translate(0, 0, 1));
        // Part delta gives (1,1,0); joints give (3,1,0) and (-1,5,0).
        // Their weighted sum is (0,4,0); the camera pose adds one along z.
        float unit = 1.0F / (float) Math.sqrt(10);
        assertVertex(out, 0, 4, 1, unit, 3 * unit, 0);
    }

    @Test
    void rigidAndWeightedSingleJointPathsWriteTheSameVertex() throws Exception {
        ByteBuffer fast = buffer();
        ByteBuffer general = buffer();
        OpenMatrix4f skin = open(new Matrix4f().translate(0.3F, 0.5F, -0.8F).rotateY(0.7F));
        float[] position = {0.2F, -0.3F, 0.9F};
        float[] normal = {0.3F, 0.7F, -0.1F};
        rigid(fast, position, normal, skin, new Matrix4f(), new Matrix3f());
        weighted(general, position, normal, new int[]{0}, new float[]{1},
                new OpenMatrix4f[]{skin}, null, new Matrix4f());
        assertEquals(24, fast.position());
        assertEquals(24, general.position());
        for (int offset = 0; offset < 20; offset += 4) {
            assertEquals(fast.getFloat(offset), general.getFloat(offset), 1.0E-6F);
        }
        assertEquals(fast.getInt(20), general.getInt(20));
    }

    @Test
    void aVertexWithNoContributingJointDoesNotCreateAnOriginSpike() throws Exception {
        ByteBuffer out = buffer();
        weighted(out, new float[]{4, 5, 6}, new float[]{0, 1, 0},
                new int[]{99}, new float[]{1}, new OpenMatrix4f[]{new OpenMatrix4f()}, null,
                new Matrix4f());
        assertEquals(0, out.position());
    }

    private static void rigid(ByteBuffer out, float[] position, float[] normal, OpenMatrix4f skin,
                              Matrix4f pose, Matrix3f normalPose) throws Exception {
        Method writer = YsmCpuRenderPath.class.getDeclaredMethod("skinVertexRigid", ByteBuffer.class,
                VertexBuilder.class, float[].class, float[].class, float[].class,
                OpenMatrix4f.class, Matrix4f.class, Matrix3f.class);
        writer.setAccessible(true);
        writer.invoke(null, out, VERTEX, position, normal, new float[]{0.25F, 0.75F}, skin, pose, normalPose);
    }

    private static void weighted(ByteBuffer out, float[] position, float[] normal, int[] indices,
                                 float[] weights, OpenMatrix4f[] joints, OpenMatrix4f delta,
                                 Matrix4f pose) throws Exception {
        Method writer = YsmCpuRenderPath.class.getDeclaredMethod("skinVertexWeighted", ByteBuffer.class,
                VertexBuilder.class, float[].class, float[].class, float[].class, int[].class,
                int[][].class, int[][].class, float[].class, OpenMatrix4f[].class, int.class,
                OpenMatrix4f.class, Matrix4f.class, Matrix3f.class);
        writer.setAccessible(true);
        int[] weightIndices = new int[weights.length];
        for (int i = 0; i < weightIndices.length; i++) weightIndices[i] = i;
        writer.invoke(null, out, VERTEX, position, normal, new float[]{0.25F, 0.75F},
                new int[]{indices.length}, new int[][]{indices}, new int[][]{weightIndices},
                weights, joints, joints.length, delta, pose, new Matrix3f());
    }

    private static void assertVertex(ByteBuffer out, float x, float y, float z, float nx, float ny, float nz) {
        assertEquals(24, out.position(), "one complete vertex, including its packed normal");
        assertEquals(x, out.getFloat(0), 1.0E-5F);
        assertEquals(y, out.getFloat(4), 1.0E-5F);
        assertEquals(z, out.getFloat(8), 1.0E-5F);
        assertEquals(0.25F, out.getFloat(12));
        assertEquals(0.75F, out.getFloat(16));
        int packed = out.getInt(20);
        assertEquals(nx, signedNormal(packed, 0), 0.004F);
        assertEquals(ny, signedNormal(packed, 10), 0.004F);
        assertEquals(nz, signedNormal(packed, 20), 0.004F);
    }

    private static float signedNormal(int packed, int shift) {
        int component = (packed >>> shift) & 1023;
        return (component >= 512 ? component - 1024 : component) / 511.0F;
    }

    private static ByteBuffer buffer() { return ByteBuffer.allocate(24).order(ByteOrder.nativeOrder()); }

    private static OpenMatrix4f open(Matrix4f m) {
        OpenMatrix4f out = new OpenMatrix4f();
        out.m00=m.m00(); out.m01=m.m01(); out.m02=m.m02(); out.m03=m.m03();
        out.m10=m.m10(); out.m11=m.m11(); out.m12=m.m12(); out.m13=m.m13();
        out.m20=m.m20(); out.m21=m.m21(); out.m22=m.m22(); out.m23=m.m23();
        out.m30=m.m30(); out.m31=m.m31(); out.m32=m.m32(); out.m33=m.m33();
        return out;
    }
}
