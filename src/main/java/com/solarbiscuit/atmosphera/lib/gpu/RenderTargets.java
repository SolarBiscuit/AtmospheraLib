package com.solarbiscuit.atmosphera.lib.gpu;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL30C;

import java.nio.ByteBuffer;

/**
 * Framebuffers for post passes.
 * <ul>
 *   <li>{@link #scene()}: the framebuffer the world is being drawn into when the pass runs (normally Minecraft's main
 *       target, but render-scale and similar mods draw the level into their own and copy it to the main one later),
 *       with its depth and color textures and size, asked from GL and cached per framebuffer.</li>
 *   <li>{@link #bindColorOnly(Scene)}: a framebuffer whose only attachment is the scene's color texture, so a
 *       composite can sample the scene depth texture without a feedback loop.</li>
 *   <li>{@link Target}: off-screen color targets sized as a fraction of the scene, reallocated when it changes.</li>
 * </ul>
 * Formats are GL 3.3 color-renderable on every vendor: {@code GL_RGBA16F}, {@code GL_RGBA8}, {@code GL_R16F},
 * {@code GL_RG16F}. Texture memory is reported to {@link GpuResources} for {@code /atmosphera status}. Render thread only.
 */
public final class RenderTargets {
    /**
     * The framebuffer being drawn into, as found when a pass starts.
     *
     * @param depthTexture 0 when the depth attachment is not a texture (then nothing can read it)
     * @param colorTexture 0 when color attachment 0 is not a texture
     * @param isMain       whether it is Minecraft's main render target
     */
    public record Scene(int framebuffer, int depthTexture, int colorTexture, int width, int height, boolean isMain) {
        public boolean usable() {
            return framebuffer != 0 && depthTexture != 0 && colorTexture != 0 && width > 0 && height > 0;
        }
    }

    private static int colorFbo;
    private static int colorFboTexture;
    private static int colorFboWidth;
    private static int colorFboHeight;
    private static Scene cached;
    private static int cachedMainWidth;
    private static int cachedMainHeight;
    private static int cachedMainColor;
    private static int cachedMainDepth;
    private static long cachedFrame;

    private RenderTargets() {
    }

    /**
     * @param divisor  1 = full size, 2 = half width and height, 4 = quarter (1/16 of the pixels), ...
     * @param linear   bilinear filtering (for upsampling) instead of nearest
     */
    public static Target create(String owner, int divisor, int internalFormat, boolean linear) {
        return new Target(owner, Math.max(1, divisor), internalFormat, linear);
    }

    /**
     * The framebuffer bound for drawing now, with its attachments. Cached until it, the window size or (0.16.1) the main
     * target's textures change: a target rebuilt at the same size (a stencil buffer turned on, another mod) kept its
     * framebuffer id, and passes went on with the deleted textures. Another mod's framebuffer is asked once a frame.
     */
    public static Scene scene() {
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        int fbo = AtmosGl.getInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        if (cached != null && cached.framebuffer() == fbo && main.width == cachedMainWidth
                && main.height == cachedMainHeight && main.getColorTextureId() == cachedMainColor
                && main.getDepthTextureId() == cachedMainDepth
                && (fbo == main.frameBufferId || fbo == 0 || cachedFrame == AtmosClient.frame())) {
            return cached;
        }
        Scene before = cached;
        cachedMainWidth = main.width;
        cachedMainHeight = main.height;
        cachedMainColor = main.getColorTextureId();
        cachedMainDepth = main.getDepthTextureId();
        cachedFrame = AtmosClient.frame();
        if (fbo == 0) {
            cached = new Scene(0, 0, 0, 0, 0, false);
            AtmospheraLib.LOGGER.warn("Post passes: the world is drawn straight to the window (framebuffer 0); "
                    + "passes that read depth are skipped.");
            return cached;
        }
        int previousRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        GlCalls.bindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fbo);
        int depthType = attachment(GL30C.GL_DEPTH_ATTACHMENT, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        int depthName = attachment(GL30C.GL_DEPTH_ATTACHMENT, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        if (depthType == GL11C.GL_NONE) {
            depthType = attachment(GL30C.GL_DEPTH_STENCIL_ATTACHMENT, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
            depthName = attachment(GL30C.GL_DEPTH_STENCIL_ATTACHMENT, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        }
        int colorType = attachment(GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        int colorName = attachment(GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        GlCalls.bindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, previousRead);

        int depth = depthType == GL11C.GL_TEXTURE ? depthName : 0;
        int color = colorType == GL11C.GL_TEXTURE ? colorName : 0;
        int width = 0;
        int height = 0;
        int depthFormat = 0;
        int compare = 0;
        int previousUnit = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE15);
        int previous15 = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D); // 0.18.0 (GPU-015): a terrain sampler may live here
        if (color != 0) {
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, color);
            width = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
            height = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
        }
        if (depth != 0) {
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, depth);
            depthFormat = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_INTERNAL_FORMAT);
            compare = GL11C.glGetTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE);
        }
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, previous15);
        GL13C.glActiveTexture(previousUnit);

        cached = new Scene(fbo, depth, color, width, height, fbo == main.frameBufferId);
        if (cached.equals(before)) {
            return cached;
        }
        AtmospheraLib.LOGGER.info("Post passes draw into framebuffer {}{} ({}x{}): depth {} 0x{} compare 0x{}, color {}; "
                        + "main target is framebuffer {} ({}x{}, depth {}, color {})", fbo, cached.isMain() ? " (main)" : "",
                width, height, depthType == GL11C.GL_TEXTURE ? "texture " + depthName : "type 0x" + Integer.toHexString(depthType),
                Integer.toHexString(depthFormat), Integer.toHexString(compare),
                colorType == GL11C.GL_TEXTURE ? "texture " + colorName : "type 0x" + Integer.toHexString(colorType),
                main.frameBufferId, main.width, main.height, main.getDepthTextureId(), main.getColorTextureId());
        return cached;
    }

    /**
     * Binds a framebuffer whose only attachment is the scene's color texture and sets the viewport to the scene size.
     * Returns false (nothing bound) when the scene has no color texture or the framebuffer is incomplete.
     */
    public static boolean bindColorOnly(Scene scene) {
        if (scene.colorTexture() == 0) {
            return false;
        }
        if (colorFbo == 0) {
            colorFbo = GpuResources.framebuffer("scene color (no depth)");
        }
        // Read and draw, so the scene framebuffer (whose depth the pass samples) is not left bound for reading.
        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, colorFbo);
        // Attached again every time: a window resize deletes the main target's textures and creates new ones that
        // usually get the same ids, but this framebuffer would keep drawing into the deleted (invisible) one.
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D,
                scene.colorTexture(), 0);
        // 0.16.1: checked again after a resize too (the new texture usually has the old one's id).
        if (scene.colorTexture() != colorFboTexture || scene.width() != colorFboWidth || scene.height() != colorFboHeight) {
            colorFboTexture = scene.colorTexture();
            colorFboWidth = scene.width();
            colorFboHeight = scene.height();
            int status = GL30C.glCheckFramebufferStatus(GL30C.GL_DRAW_FRAMEBUFFER);
            if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                AtmospheraLib.LOGGER.warn("Scene color framebuffer incomplete: 0x{}", Integer.toHexString(status));
                colorFboTexture = 0;
                GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, scene.framebuffer()); // 0.18.0 (GPU-016): as documented
                return false;
            }
        }
        GL11C.glViewport(0, 0, scene.width(), scene.height());
        return true;
    }

    private static int attachment(int attachment, int parameter) {
        return GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_READ_FRAMEBUFFER, attachment, parameter);
    }

    public static void deleteShared() {
        if (colorFbo != 0) {
            GpuResources.deleteFramebuffer(colorFbo);
            colorFbo = 0;
            colorFboTexture = 0;
        }
        cached = null;
    }

    /** 0.23.1: a target of a size of its own, whatever the screen's: call {@link Target#ensure(int, int)} before each use. */
    public static Target sized(String owner, int internalFormat, boolean linear) {
        return new Target(owner, 1, internalFormat, linear);
    }

    /** A ping-pong pair for temporal passes (0.6.0). */
    public static History history(String owner, int divisor, int internalFormat) {
        return new History(owner, divisor, internalFormat);
    }

    /**
     * Two targets of the same size: each frame a pass reads {@link #previous()} (last frame's result) and writes
     * {@link #current()}, then calls {@link #swap()}. {@link #valid()} is false after a (re)allocation, and the
     * owner resets it with {@link #invalidate()} when the view is not continuous (dimension change, teleport, a skipped
     * frame): the pass must then ignore the history.
     */
    public static final class History {
        private final Target a;
        private final Target b;
        private boolean flip;
        private boolean valid;
        private int width;
        private int height;

        private History(String owner, int divisor, int internalFormat) {
            a = new Target(owner + " (history A)", Math.max(1, divisor), internalFormat, true);
            b = new Target(owner + " (history B)", Math.max(1, divisor), internalFormat, true);
        }

        public boolean ensure(Scene scene) {
            boolean ok = a.ensure(scene) && b.ensure(scene);
            if (!ok || a.width() != width || a.height() != height) {
                width = a.width();
                height = a.height();
                valid = false;
            }
            return ok;
        }

        public Target current() {
            return flip ? b : a;
        }

        public Target previous() {
            return flip ? a : b;
        }

        /** After writing {@link #current()}: it becomes the previous one, and the history is valid. */
        public void swap() {
            flip = !flip;
            valid = true;
        }

        public boolean valid() {
            return valid;
        }

        public void invalidate() {
            valid = false;
        }

        public void release() {
            a.release();
            b.release();
            valid = false;
            width = height = 0;
        }
    }

    /** One color texture with its framebuffer. */
    public static final class Target {
        private final String owner;
        private final int divisor;
        private final int internalFormat;
        private final boolean linear;
        private int texture;
        private int framebuffer;
        private int width;
        private int height;
        private int failedWidth = -1;
        private int failedHeight = -1;

        private Target(String owner, int divisor, int internalFormat, boolean linear) {
            this.owner = owner;
            this.divisor = divisor;
            this.internalFormat = internalFormat;
            this.linear = linear;
        }

        /** (Re)allocates to the scene size / divisor. Call before each use; cheap when nothing changed. */
        public boolean ensure(Scene scene) {
            return ensure(Math.max(1, (scene.width() + divisor - 1) / divisor),
                    Math.max(1, (scene.height() + divisor - 1) / divisor));
        }

        /** 0.23.1: (re)allocates to {@code w} by {@code h}, for a {@link RenderTargets#sized} target. */
        public boolean ensure(int w, int h) {
            if (texture != 0 && w == width && h == height) {
                return true;
            }
            if (w == failedWidth && h == failedHeight) {
                // 0.11.1: incomplete at this size before; try again only when the size changes.
                return false;
            }
            free();
            width = w;
            height = h;
            // 0.11.0: the shared allocation (Textures), which this method held privately.
            int filter = linear ? GL11C.GL_LINEAR : GL11C.GL_NEAREST;
            texture = Textures.create2D(owner, w, h, internalFormat, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, filter,
                    GL13C.GL_CLAMP_TO_EDGE);
            framebuffer = Textures.framebuffer(owner, texture);
            if (framebuffer == 0) {
                free();
                failedWidth = w;
                failedHeight = h;
                return false;
            }
            return true;
        }

        private void forgetFailure() {
            failedWidth = failedHeight = -1;
        }

        /** Binds the framebuffer (read and draw, see {@link #bindColorOnly}) and sets the viewport. */
        public void bindWrite() {
            GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
            GL11C.glViewport(0, 0, width, height);
        }

        public int texture() {
            return texture;
        }

        public int width() {
            return width;
        }

        public int height() {
            return height;
        }

        /** Frees the target; the next {@link #ensure} tries again, also at a size that failed before (0.18.0, GPU-017). */
        public void release() {
            free();
            forgetFailure();
        }

        private void free() {
            if (framebuffer != 0) {
                GpuResources.deleteFramebuffer(framebuffer);
                framebuffer = 0;
            }
            if (texture != 0) {
                GpuResources.deleteTexture(texture);
                texture = 0;
            }
            width = height = 0;
        }

    }
}
