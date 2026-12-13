package com.ysmef.compat.gpu;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class YsmGpuWeightsTest {
    @Test
    void packedInfluencesFollowTheVertexAndKeepTheirExactSlots() {
        int[] joints = {7, 2, 5, 4};
        int[] indices = {2, 1, 3, 0};
        float[] weights = {.125f, .125f, .5f, .25f};
        assertTrue(YsmGpuMesh.validSkin(4, joints, indices, weights, 20));
        ByteBuffer out = ByteBuffer.allocate(52).order(ByteOrder.nativeOrder());
        out.position(24);
        YsmGpuMesh.putSkin(out, 500, 4, joints, indices, weights, YsmGpuMesh.PAINTED_STRIDE);
        assertEquals(52, out.position());
        assertEquals(7, out.getShort(24));
        assertEquals(500, out.getShort(26));
        assertEquals(4, out.get(29));
        for (int i = 1; i < 4; i++) assertEquals(joints[i], out.getShort(28 + 2 * i));
        for (int i = 0; i < 4; i++) assertEquals(weights[indices[i]], out.getFloat(36 + 4 * i));
        out.position(24);
        YsmGpuMesh.putSkin(out, 3, 1, new int[]{6}, new int[]{0}, new float[]{1}, YsmGpuMesh.VERTEX_STRIDE);
        assertEquals(32, out.position());
        assertEquals(6, out.getShort(24));
        assertEquals(1, out.get(29));
    }

    @Test
    void malformedWeightsNeverReachGl() {
        int[] two = {0, 1};
        assertFalse(YsmGpuMesh.validSkin(2, two, two, new float[]{Float.NaN, 1}, 20));
        assertFalse(YsmGpuMesh.validSkin(2, two, two, new float[]{1, 1}, 20));
        assertFalse(YsmGpuMesh.validSkin(2, two, two, new float[]{0, 1}, 1));
        assertFalse(YsmGpuMesh.validSkin(2, two, new int[]{0, -1}, new float[]{.5f}, 20));
        assertFalse(YsmGpuMesh.validSkin(5, new int[5], new int[5], new float[]{.2f}, 20));
    }
}
