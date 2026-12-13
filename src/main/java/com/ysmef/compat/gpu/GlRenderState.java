package com.ysmef.compat.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * Snapshot/restore of the small set of GL states the direct skinning paths
 * modify (cull face, blend enable and factors, depth test, depth write).
 *
 * The vanilla renderer usually re-establishes its own state per RenderType,
 * but non-standard render chains (custom blend/depth-mask render types, other
 * mods' passes) rely on callers leaving GL state untouched, and leaving
 * depthMask(true) behind after a translucent draw lets that draw pollute depth
 * for everything after it. Both the GPU and the CPU skinning path therefore
 * capture before and restore after their draw.
 *
 * <p><b>Why GL state queries still run per draw.</b> The capture happens once per
 * YSM mesh draw, so a state-tracking shortcut was considered. Minecraft's
 * {@code GlStateManager} does track blend/cull/depth-test in its own fields, but
 * none of them is readable without a new accessor Mixin, and the depth-write
 * mask is not tracked there at all (only written by {@code depthMask}); reading
 * it back would need either a Mixin into the GL state or the same
 * {@code glGetBooleanv} call. Adding Mixin accessors for these driver-cached
 * state queries is a larger, riskier change than this fix and would couple this
 * utility to Minecraft's private state layout, so the queries are kept as they
 * are. What this class does remove is the per-draw allocation: the
 * {@link Snapshot} is pooled on the render thread (see below) instead of being
 * created for every mesh draw.
 *
 * Render-thread only (glIsEnabled/glGetBooleanv and the restore calls must run
 * on the GL thread); the depth-write scratch buffer is a static reused by every
 * capture and the snapshot pool is a per-thread stack, because both paths are
 * single-threaded by contract.
 */
public final class GlRenderState {

    private static final ByteBuffer DEPTH_WRITE_SCRATCH = ByteBuffer.allocateDirect(16);

    /** Per-thread stack of recycled snapshots; capture() and restore() are paired on one thread. */
    private static final ThreadLocal<ArrayDeque<Snapshot>> SNAPSHOT_POOL =
            ThreadLocal.withInitial(ArrayDeque::new);

    /**
     * Upper bound on pooled snapshots. The render paths nest at most one
     * capture/restore pair (capture() ... finally restore()); the cap only keeps
     * an unbalanced caller from growing the pool without bound.
     */
    private static final int MAX_POOLED_SNAPSHOTS = 8;

    private GlRenderState() {}

    /**
     * Mutable state snapshot, valid only between its {@link #capture()} and
     * {@link #restore(Snapshot)} calls. After restore it is returned to the
     * render thread's pool and may be handed to the next capture - callers must
     * not retain the reference past the restore.
     */
    public static final class Snapshot {
        public boolean cull;
        public boolean blend;
        public boolean depthTest;
        public boolean depthWrite;
        private int blendSourceRgb, blendTargetRgb, blendSourceAlpha, blendTargetAlpha;
        /** Guard against recycling the same snapshot twice (which would alias one object into two captures). */
        private boolean checkedOut;

        private Snapshot() {
        }

        private void set(boolean cull, boolean blend, boolean depthTest, boolean depthWrite) {
            this.cull = cull;
            this.blend = blend;
            this.depthTest = depthTest;
            this.depthWrite = depthWrite;
        }
    }

    public static Snapshot capture() {
        // Kept: see the class comment on why these state queries cannot be
        // replaced by Minecraft-side state reads without a new Mixin. The
        // depth-write scratch buffer is the single static above - reused, never
        // reallocated per draw.
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        DEPTH_WRITE_SCRATCH.clear();
        GL11.glGetBooleanv(GL11.GL_DEPTH_WRITEMASK, DEPTH_WRITE_SCRATCH);
        boolean depthWrite = DEPTH_WRITE_SCRATCH.get(0) != 0;

        ArrayDeque<Snapshot> pool = SNAPSHOT_POOL.get();
        Snapshot snapshot = pool.pollFirst();
        if (snapshot == null) {
            snapshot = new Snapshot();
        }
        snapshot.set(cull, blend, depthTest, depthWrite);
        // The translucent pass calls defaultBlendFunc(), which changes factors independently
        // of the blend enable bit. Restoring only that bit leaks the new recipe to the caller.
        snapshot.blendSourceRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        snapshot.blendTargetRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        snapshot.blendSourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        snapshot.blendTargetAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        snapshot.checkedOut = true;
        return snapshot;
    }

    /** Restore the exact states captured earlier and recycle the snapshot. */
    public static void restore(Snapshot snapshot) {
        if (snapshot == null || !snapshot.checkedOut) {
            // Defensive: a null/double restore must not poison the pool with an
            // object another capture may already own. The render paths never do
            // this; the check costs one field read.
            return;
        }
        snapshot.checkedOut = false;
        try {
            RenderSystem.blendFuncSeparate(snapshot.blendSourceRgb, snapshot.blendTargetRgb,
                    snapshot.blendSourceAlpha, snapshot.blendTargetAlpha);
            if (snapshot.cull) {
                RenderSystem.enableCull();
            } else {
                RenderSystem.disableCull();
            }
            if (snapshot.blend) {
                RenderSystem.enableBlend();
            } else {
                RenderSystem.disableBlend();
            }
            if (snapshot.depthTest) {
                RenderSystem.enableDepthTest();
            } else {
                RenderSystem.disableDepthTest();
            }
            RenderSystem.depthMask(snapshot.depthWrite);
        } finally {
            ArrayDeque<Snapshot> pool = SNAPSHOT_POOL.get();
            if (pool.size() < MAX_POOLED_SNAPSHOTS) {
                pool.push(snapshot);
            }
        }
    }

    /**
     * Pack a normalized normal into the GL_INT_2_10_10_10_REV layout shared by
     * the GPU and CPU skinning paths (the shaders unpack with the same layout).
     */
    public static int packNormal(float x, float y, float z) {
        float len = (float) Math.sqrt(x * x + y * y + z * z);
        if (len > 1e-6f) {
            x /= len;
            y /= len;
            z /= len;
        }
        int xi = Math.max(-511, Math.min(511, Math.round(x * 511)));
        int yi = Math.max(-511, Math.min(511, Math.round(y * 511)));
        int zi = Math.max(-511, Math.min(511, Math.round(z * 511)));
        return (xi & 0x3FF) | ((yi & 0x3FF) << 10) | ((zi & 0x3FF) << 20);
    }
}
