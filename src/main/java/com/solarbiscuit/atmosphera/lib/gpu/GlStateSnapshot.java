package com.solarbiscuit.atmosphera.lib.gpu;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

/**
 * Saves the GL state a fullscreen pass usually changes and puts it back exactly, so vanilla's {@code GlStateManager}
 * cache stays true: draw and read framebuffers, program, active texture unit, viewport, blend (enable and functions), depth test,
 * depth mask, cull, scissor (enable and box), stencil and color mask. Texture bindings are not saved: passes use units 12 to 15, which
 * {@code GlStateManager} does not track, and leave them bound to 0. Render thread only.
 * <pre>
 * GlStateSnapshot saved = GlStateSnapshot.save();   // also disables depth/cull/scissor/stencil/blend, full color mask
 * ... draw ...
 * saved.restore();
 * </pre>
 * Since 0.3.23 the values {@code GlStateManager} caches come from its cache once {@link GlStateCache} has checked
 * them against the driver, and the vertex array binding is saved too. Since 0.24.5 that and the stencil test are mostly known without a
 * question ({@link KnownState}), and the scissor box is saved only while the scissor test is on.
 * Snapshots are pooled (0.3.22): {@link #restore()} returns the instance, so do not use it after restoring. Nested
 * saves are fine. A snapshot never restored is simply not reused.
 */
public final class GlStateSnapshot {
    private int drawFramebuffer;
    private int readFramebuffer;
    private int program;
    private int vertexArray;
    private int activeTexture;
    private final int[] viewport = new int[4];
    private boolean blend;
    private int blendSrcRgb;
    private int blendDstRgb;
    private int blendSrcAlpha;
    private int blendDstAlpha;
    private boolean depthTest;
    private boolean depthMask;
    private boolean cull;
    private boolean scissor;
    private boolean stencil;
    private final boolean[] colorMask = new boolean[4];
    private final int[] scissorBox = new int[4];
    /** 0.24.5: false when the scissor test was off and the driver was not asked: whoever turns it on sets its box as well. */
    private boolean scissorBoxRead;

    /** Free snapshots (render thread only). */
    private static GlStateSnapshot[] pool = new GlStateSnapshot[4];
    private static int pooled;
    private boolean inUse;
    private static int open;
    /** 0.17.9: true while a nested snapshot reads its values, which then all come from the driver. */
    private static boolean direct;
    /** 0.11.1: the snapshots not yet restored, oldest first (PostPasses restores what a throwing pass left open). */
    private static GlStateSnapshot[] stack = new GlStateSnapshot[8];
    private static final int[] VIEWPORT_CHECK = new int[4];
    private static final boolean[] MASK_CHECK = new boolean[4];

    private GlStateSnapshot() {
    }

    /** Saves, then sets a neutral state: no depth test or writes, no cull/scissor/stencil/blend, full color mask. */
    public static GlStateSnapshot save() {
        GlStateSnapshot s = pooled > 0 ? pool[--pooled] : new GlStateSnapshot();
        // 0.17.9 (deep-dive GPU-001/018): inside another snapshot the outer save already changed blend, depth, cull and
        // the rest with raw GL calls, so vanilla's cache no longer matches the driver: a nested snapshot reads the driver.
        boolean nested = open > 0;
        if (ReadCost.ON && !nested) {
            ReadCost.measure();
        }
        // Not cached by vanilla: always from the driver.
        s.drawFramebuffer = AtmosGl.getInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        s.readFramebuffer = AtmosGl.getInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        s.program = AtmosGl.getInteger(GL20C.GL_CURRENT_PROGRAM);
        // 0.24.5: each of these three makes Mesa's GL thread finish its queue first (KnownState); the three above do not.
        boolean known = !nested && KnownState.known();
        if (known) {
            s.vertexArray = KnownState.vertexArray();
            s.stencil = KnownState.stencil();
        } else {
            s.vertexArray = AtmosGl.getInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
            s.stencil = AtmosGl.isEnabled(GL11C.GL_STENCIL_TEST);
            if (!nested) {
                KnownState.answered(s.vertexArray, s.stencil);
            }
        }
        // Cached by GlStateManager: from its cache once the check trusts the value (0.3.23, see GlStateCache).
        boolean verify = !nested && GlStateCache.beginSnapshot();
        direct = nested;
        try {
            s.readCached(verify);
        } catch (RuntimeException e) {
            GlStateCache.disable(e);
            s.readCached(false);
        } finally {
            direct = false;
        }
        s.scissorBoxRead = !known || s.scissor;
        if (s.scissorBoxRead) {
            AtmosGl.getIntegerv(GL11C.GL_SCISSOR_BOX, s.scissorBox);
        }
        // 0.17.9: on the stack only once fully read, so a throw above leaves no half-read snapshot to restore.
        s.inUse = true;
        if (open == stack.length) {
            stack = java.util.Arrays.copyOf(stack, open * 2);
        }
        stack[open] = s;
        open++;
        GL11C.glDisable(GL11C.GL_BLEND);
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthMask(false);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        GL11C.glDisable(GL11C.GL_STENCIL_TEST);
        GL11C.glColorMask(true, true, true, true);
        PerfCounters.state(7);
        return s;
    }

    public void restore() {
        if (!inUse) {
            return; // 0.17.9: restored already (or pooled): its values may be another pass's by now
        }
        PerfCounters.state(16);
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFramebuffer);
        GL20C.glUseProgram(program);
        GL30C.glBindVertexArray(vertexArray);
        KnownState.restored(vertexArray);
        GL13C.glActiveTexture(activeTexture);
        GL11C.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        GL14C.glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
        set(GL11C.GL_BLEND, blend);
        set(GL11C.GL_DEPTH_TEST, depthTest);
        GL11C.glDepthMask(depthMask);
        set(GL11C.GL_CULL_FACE, cull);
        set(GL11C.GL_SCISSOR_TEST, scissor);
        if (scissorBoxRead) {
            GL11C.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
        }
        set(GL11C.GL_STENCIL_TEST, stencil);
        GL11C.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        {
            inUse = false;
            // Normally the newest; a snapshot restored out of order is taken out of the middle.
            for (int i = open - 1; i >= 0; i--) {
                if (stack[i] == this) {
                    System.arraycopy(stack, i + 1, stack, i, open - 1 - i);
                    break;
                }
            }
            open--;
            stack[open] = null;
            if (pooled == pool.length) {
                pool = java.util.Arrays.copyOf(pool, pooled * 2);
            }
            pool[pooled++] = this;
        }
    }

    /** 0.11.1: how many snapshots are open, for {@link #restoreAbove}. */
    public static int depth() {
        return open;
    }

    /** 0.11.1: restores, newest first, every snapshot opened after {@code depth} was read (after an exception). */
    public static void restoreAbove(int depth) {
        while (open > depth && open > 0) {
            stack[open - 1].restore();
        }
    }

    /** Snapshots taken and not yet restored (GlslPrograms.drawFullscreen leaves the VAO to the snapshot then). */
    static int openCount() {
        return open;
    }

    /**
     * The values GlStateManager caches. A value comes from the cache when GlStateCache trusts it and this is not a
     * checking snapshot; otherwise from the driver, compared with the cache while checking.
     */
    private void readCached(boolean verify) {
        try {
            readCachedOrThrow(verify);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private void readCachedOrThrow(boolean verify) throws IllegalAccessException {
        if (!direct && GlStateCache.trusted(GlStateCache.ACTIVE_TEXTURE) && !verify) {
            activeTexture = GlStateCache.activeTexture();
        } else {
            activeTexture = AtmosGl.getInteger(GL13C.GL_ACTIVE_TEXTURE);
            if (verify) GlStateCache.compare(GlStateCache.ACTIVE_TEXTURE, activeTexture == GlStateCache.activeTexture());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.VIEWPORT) && !verify) {
            GlStateCache.viewport(viewport);
        } else {
            AtmosGl.getIntegerv(GL11C.GL_VIEWPORT, viewport);
            if (verify) {
                GlStateCache.viewport(VIEWPORT_CHECK);
                GlStateCache.compare(GlStateCache.VIEWPORT, java.util.Arrays.equals(viewport, VIEWPORT_CHECK));
            }
        }
        if (!direct && GlStateCache.trusted(GlStateCache.BLEND) && !verify) {
            blend = GlStateCache.blend();
        } else {
            blend = AtmosGl.isEnabled(GL11C.GL_BLEND);
            if (verify) GlStateCache.compare(GlStateCache.BLEND, blend == GlStateCache.blend());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.BLEND_RGB) && !verify) {
            blendSrcRgb = GlStateCache.blendSrcRgb();
            blendDstRgb = GlStateCache.blendDstRgb();
        } else {
            blendSrcRgb = AtmosGl.getInteger(GL14C.GL_BLEND_SRC_RGB);
            blendDstRgb = AtmosGl.getInteger(GL14C.GL_BLEND_DST_RGB);
            if (verify) GlStateCache.compare(GlStateCache.BLEND_RGB,
                    blendSrcRgb == GlStateCache.blendSrcRgb() && blendDstRgb == GlStateCache.blendDstRgb());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.BLEND_ALPHA) && !verify) {
            blendSrcAlpha = GlStateCache.blendSrcAlpha();
            blendDstAlpha = GlStateCache.blendDstAlpha();
        } else {
            blendSrcAlpha = AtmosGl.getInteger(GL14C.GL_BLEND_SRC_ALPHA);
            blendDstAlpha = AtmosGl.getInteger(GL14C.GL_BLEND_DST_ALPHA);
            if (verify) GlStateCache.compare(GlStateCache.BLEND_ALPHA,
                    blendSrcAlpha == GlStateCache.blendSrcAlpha() && blendDstAlpha == GlStateCache.blendDstAlpha());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.DEPTH_TEST) && !verify) {
            depthTest = GlStateCache.depthTest();
        } else {
            depthTest = AtmosGl.isEnabled(GL11C.GL_DEPTH_TEST);
            if (verify) GlStateCache.compare(GlStateCache.DEPTH_TEST, depthTest == GlStateCache.depthTest());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.DEPTH_MASK) && !verify) {
            depthMask = GlStateCache.depthMask();
        } else {
            depthMask = AtmosGl.getBoolean(GL11C.GL_DEPTH_WRITEMASK);
            if (verify) GlStateCache.compare(GlStateCache.DEPTH_MASK, depthMask == GlStateCache.depthMask());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.CULL) && !verify) {
            cull = GlStateCache.cull();
        } else {
            cull = AtmosGl.isEnabled(GL11C.GL_CULL_FACE);
            if (verify) GlStateCache.compare(GlStateCache.CULL, cull == GlStateCache.cull());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.SCISSOR) && !verify) {
            scissor = GlStateCache.scissor();
        } else {
            scissor = AtmosGl.isEnabled(GL11C.GL_SCISSOR_TEST);
            if (verify) GlStateCache.compare(GlStateCache.SCISSOR, scissor == GlStateCache.scissor());
        }
        if (!direct && GlStateCache.trusted(GlStateCache.COLOR_MASK) && !verify) {
            GlStateCache.colorMask(colorMask);
        } else {
            AtmosGl.countQuery();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer mask = stack.malloc(4);
                GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, mask);
                for (int i = 0; i < 4; i++) {
                    colorMask[i] = mask.get(i) != 0;
                }
            }
            if (verify) {
                GlStateCache.colorMask(MASK_CHECK);
                GlStateCache.compare(GlStateCache.COLOR_MASK, java.util.Arrays.equals(colorMask, MASK_CHECK));
            }
        }
    }

    private static void set(int cap, boolean on) {
        if (on) {
            GL11C.glEnable(cap);
        } else {
            GL11C.glDisable(cap);
        }
    }
}
