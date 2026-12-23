package com.solarbiscuit.atmosphera.lib.compat.dh;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.LibConfig;
import com.solarbiscuit.atmosphera.lib.compat.ShaderPackState;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * 0.12.0: the LOD surface pass on Distant Horizons. DH 3.2.0 has no hook in its terrain shaders, so the features that
 * shade NeoVoxy's LODs in their fragment stage (Lumis's sun, Torrente's water) cannot reach DH's. This
 * pass runs once a frame on {@code DhApiBeforeApplyShaderRenderEvent}, after DH drew (and fogged) its LODs into its
 * color texture and before it composites them, and rewrites that color:
 * <ol>
 *   <li>DH's color is copied (blit) to a texture of the same format.</li>
 *   <li>A GLSL 3.30 fullscreen pass draws into DH's color. Per LOD pixel it rebuilds the camera-relative position from
 *       DH's depth (DH's near and far planes, {@code atmos_dhDistance}) and the frame's inverse view-projection, the
 *       normal from the position's screen derivatives, and runs the {@link ShaderHook#LOD_SURFACE} snippets on an
 *       {@code AtmosLodSurface}.</li>
 * </ol>
 * Nothing runs while no active feature has a {@code LOD_SURFACE} snippet, with {@code dh_surface_pass} off, or under
 * a shaderpack (the pack draws DH's terrain). GPU timer {@code dh_surface}. Render thread only.
 */
public final class DhSurfacePass {
    /** Units for the snippets' samplers ({@link #addSampler}); 12 and 13 are the pass's own color copy and depth. */
    private static final int[] SAMPLER_UNITS = {14, 15, 8, 9, 10, 11};
    private static final int COLOR_UNIT = 12;
    private static final int DEPTH_UNIT = 13;

    private record Sampler(String name, IntSupplier texture) {
    }

    private static final List<Sampler> SAMPLERS = new ArrayList<>();
    private static final Matrix4f INV_VIEW_PROJ = new Matrix4f();
    private static long matrixFrame = -1;

    private static int program;
    private static boolean failed;
    private static long programSignature = Long.MIN_VALUE;
    private static int uColor;
    private static int uDepth;
    private static int uInvViewProj;
    private static int[] uSamplers = new int[0];

    private static int copyTexture;
    private static int copyWidth;
    private static int copyHeight;
    private static int copyFormat;
    private static int sourceColor;
    private static int readFramebuffer;
    private static int copyFramebuffer;

    private static long runs;
    private static String problem;

    // Saved GL state (render thread; the pass runs inside DH's render, which manages GL state itself)
    private static final int[] VIEWPORT = new int[4];
    private static final boolean[] COLOR_MASK = new boolean[4];
    private static final int[] SAVED_UNITS = new int[2 + SAMPLER_UNITS.length];
    private static final int[] SAVED_TEXTURES = new int[SAVED_UNITS.length];
    private static final int[] SAVED_SAMPLERS = new int[SAVED_UNITS.length];

    private DhSurfacePass() {
    }

    /**
     * A sampler a {@link ShaderHook#LOD_SURFACE_DECL} snippet declares (without a binding): the pass binds
     * {@code texture} to a free unit and sets the uniform. At most 6. Mod construction or client setup.
     */
    public static synchronized void addSampler(String uniformName, IntSupplier texture) {
        if (SAMPLERS.size() >= SAMPLER_UNITS.length) {
            AtmospheraLib.LOGGER.warn("DH surface pass: no sampler unit left for {}", uniformName);
            return;
        }
        for (Sampler s : SAMPLERS) {
            if (s.name.equals(uniformName)) {
                return;
            }
        }
        SAMPLERS.add(new Sampler(uniformName, texture));
    }

    /** Forge's AFTER_SKY: this frame's inverse view-projection (camera-relative world space). */
    static void captureMatrices(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY) {
            return;
        }
        INV_VIEW_PROJ.set(event.getProjectionMatrix()).mul(event.getPoseStack().last().pose()).invert();
        matrixFrame = AtmosClient.frame();
    }

    /** Whether the pass would run this frame (some active feature has a surface snippet, option on, no pack). */
    public static boolean wanted() {
        if (LibConfig.dhSurfacePass == null || !LibConfig.dhSurfacePass.get()) {
            return false;
        }
        return !com.solarbiscuit.atmosphera.lib.state.AtmosState.packActive() && ShaderSnippets.any(AtmosFeature::isActive, ShaderHook.LOD_SURFACE);
    }

    /** From DH's before-apply-shader event (render thread). */
    static void run() {
        if (failed || AtmosClient.stopped() || !wanted()) { // 0.17.9 (COMPAT-002): nothing after shutdown
            return;
        }
        long frame = AtmosClient.frame();
        if (matrixFrame != frame) {
            return;
        }
        int color = DhBridge.colorTexture(frame);
        int depth = DhBridge.depthTexture(frame);
        if (color == 0 || depth == 0) {
            return;
        }
        long signature = signature();
        if (signature != programSignature) {
            programSignature = signature;
            build();
            if (program == 0) {
                return;
            }
        }
        GpuTimers.begin("dh_surface");
        save();
        try {
            if (!prepareCopy(color)) {
                return;
            }
            // 1: DH's color -> the copy
            GlCalls.bindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFramebuffer);
            GlCalls.bindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, copyFramebuffer);
            GL30C.glBlitFramebuffer(0, 0, copyWidth, copyHeight, 0, 0, copyWidth, copyHeight,
                    GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_NEAREST);
            // 2: the pass, from the copy into DH's color
            GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, readFramebuffer);
            GL11C.glViewport(0, 0, copyWidth, copyHeight);
            GL11C.glDisable(GL11C.GL_BLEND);
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glDisable(GL11C.GL_CULL_FACE);
            GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            GL11C.glDisable(GL11C.GL_STENCIL_TEST);
            GL11C.glColorMask(true, true, true, true);
            FrameUniforms.update(frame);
            GlCalls.useProgram(program);
            bind(COLOR_UNIT, copyTexture);
            bind(DEPTH_UNIT, depth);
            GL20C.glUniform1i(uColor, COLOR_UNIT);
            GL20C.glUniform1i(uDepth, DEPTH_UNIT);
            for (int i = 0; i < uSamplers.length; i++) {
                int texture;
                try {
                    texture = SAMPLERS.get(i).texture.getAsInt();
                } catch (RuntimeException | LinkageError e) {
                    com.solarbiscuit.atmosphera.lib.util.FaultLog.once("Distant Horizons surface texture " + i, "its effect is missing on the LODs", e);
                    texture = 0;
                }
                bind(SAMPLER_UNITS[i], texture);
                GL20C.glUniform1i(uSamplers[i], SAMPLER_UNITS[i]);
            }
            GL20C.glUniformMatrix4fv(uInvViewProj, false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(INV_VIEW_PROJ));
            GlslPrograms.drawFullscreen();
            runs++;
        } finally {
            restore();
            GpuTimers.end("dh_surface");
        }
    }

    private static void bind(int unit, int texture) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, texture);
        GL33C.glBindSampler(unit, 0);
    }

    /** The copy texture and the two framebuffers, matching DH's color texture (size and format). */
    private static boolean prepareCopy(int color) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + COLOR_UNIT);
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, color);
        int width = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
        int height = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
        int format = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_TEXTURE_INTERNAL_FORMAT);
        if (width <= 0 || height <= 0) {
            return false;
        }
        if (readFramebuffer == 0) {
            readFramebuffer = GpuResources.framebuffer("DH surface (DH color)");
            copyFramebuffer = GpuResources.framebuffer("DH surface (copy)");
        }
        boolean resized = copyTexture == 0 || width != copyWidth || height != copyHeight || format != copyFormat;
        if (resized) {
            if (copyTexture != 0) {
                GpuResources.deleteTexture(copyTexture);
            }
            copyTexture = GpuResources.texture("DH surface color copy");
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, copyTexture);
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, format, width, height, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE,
                    (java.nio.ByteBuffer) null);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            copyWidth = width;
            copyHeight = height;
            copyFormat = format;
            GpuResources.textureBytes(copyTexture, (long) width * height
                    * com.solarbiscuit.atmosphera.lib.gpu.Textures.bytesPerTexel(format));
            GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, copyFramebuffer);
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D,
                    copyTexture, 0);
            if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                fail("the copy framebuffer is incomplete (format 0x" + Integer.toHexString(format) + ")");
                return false;
            }
        }
        // 0.16.1: attached again every time: after a resize DH's new color texture usually has the old one's id, and this
        // framebuffer kept the deleted one (a copy of, and drawing into, a texture of another size).
        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, readFramebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, color, 0);
        if (color != sourceColor || resized) {
            sourceColor = color;
            if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                fail("DH's color texture cannot be drawn into");
                return false;
            }
        }
        return true;
    }

    private static void fail(String why) {
        failed = true;
        problem = why;
        freeTargets(); // 0.18.0 (COMPAT-011): kept until the game closed
        AtmospheraLib.LOGGER.error("[Atmosphera] DH surface pass off: {}", why);
    }

    /** Active features with surface snippets, one bit each: the program is rebuilt when it changes. */
    private static long signature() {
        long bits = 1;
        int i = 1;
        for (AtmosFeature feature : ShaderSnippets.featuresAt(ShaderHook.LOD_SURFACE_DECL, ShaderHook.LOD_SURFACE)) {
            if (feature.isActive()) {
                bits |= 1L << (i & 63);
            }
            i++;
        }
        return bits;
    }

    /**
     * The pass's fragment text for the active features (vertex: {@link GlslPrograms#FULLSCREEN_VERTEX}). Public for
     * the offline GLSL check ({@code tools/common/voxy-glsl-check}).
     */
    public static String fragmentSource() {
        StringBuilder defines = new StringBuilder();
        for (AtmosFeature feature : ShaderSnippets.featuresAt(ShaderHook.LOD_SURFACE_DECL, ShaderHook.LOD_SURFACE)) {
            if (feature.isActive()) {
                defines.append("#define ").append(feature.macro()).append('\n');
            }
        }
        return GlslPrograms.header() + defines + DhBridge.GLSL + HEAD
                + ShaderSnippets.render(ShaderHook.LOD_SURFACE_DECL) + MAIN_START
                + ShaderSnippets.render(ShaderHook.LOD_SURFACE) + MAIN_END;
    }

    private static void build() {
        if (program != 0) {
            GpuResources.deleteProgram(program);
            program = 0;
        }
        program = GlslPrograms.compile("DH LOD surface pass", GlslPrograms.FULLSCREEN_VERTEX, fragmentSource());
        if (program == 0) {
            fail("its program did not compile (see above)");
            return;
        }
        uColor = GL20C.glGetUniformLocation(program, "u_Color");
        uDepth = GL20C.glGetUniformLocation(program, "atmos_DhDepth");
        uInvViewProj = GL20C.glGetUniformLocation(program, "u_InvViewProj");
        uSamplers = new int[SAMPLERS.size()];
        for (int i = 0; i < uSamplers.length; i++) {
            uSamplers[i] = GL20C.glGetUniformLocation(program, SAMPLERS.get(i).name);
        }
    }

    private static void save() {
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, VIEWPORT);
        savedDraw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        savedRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        savedProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        savedActive = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        savedBlend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        savedDepthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        savedDepthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        savedCull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        savedScissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        savedStencil = GL11C.glIsEnabled(GL11C.GL_STENCIL_TEST);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, mask);
            for (int i = 0; i < 4; i++) {
                COLOR_MASK[i] = mask.get(i) != 0;
            }
        }
        SAVED_UNITS[0] = COLOR_UNIT;
        SAVED_UNITS[1] = DEPTH_UNIT;
        System.arraycopy(SAMPLER_UNITS, 0, SAVED_UNITS, 2, SAMPLER_UNITS.length);
        int count = 2 + uSamplers.length;
        for (int i = 0; i < count; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + SAVED_UNITS[i]);
            SAVED_TEXTURES[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            SAVED_SAMPLERS[i] = GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
        }
        savedCount = count;
    }

    private static int savedDraw;
    private static int savedRead;
    private static int savedProgram;
    private static int savedActive;
    private static boolean savedBlend;
    private static boolean savedDepthTest;
    private static boolean savedDepthMask;
    private static boolean savedCull;
    private static boolean savedScissor;
    private static boolean savedStencil;
    private static int savedCount;

    private static void restore() {
        for (int i = 0; i < savedCount; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + SAVED_UNITS[i]);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, SAVED_TEXTURES[i]);
            GL33C.glBindSampler(SAVED_UNITS[i], SAVED_SAMPLERS[i]);
        }
        GL13C.glActiveTexture(savedActive);
        GlCalls.useProgram(savedProgram);
        GlCalls.bindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, savedDraw);
        GlCalls.bindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, savedRead);
        GL11C.glViewport(VIEWPORT[0], VIEWPORT[1], VIEWPORT[2], VIEWPORT[3]);
        set(GL11C.GL_BLEND, savedBlend);
        set(GL11C.GL_DEPTH_TEST, savedDepthTest);
        GL11C.glDepthMask(savedDepthMask);
        set(GL11C.GL_CULL_FACE, savedCull);
        set(GL11C.GL_SCISSOR_TEST, savedScissor);
        set(GL11C.GL_STENCIL_TEST, savedStencil);
        GL11C.glColorMask(COLOR_MASK[0], COLOR_MASK[1], COLOR_MASK[2], COLOR_MASK[3]);
    }

    private static void set(int cap, boolean on) {
        if (on) {
            GL11C.glEnable(cap);
        } else {
            GL11C.glDisable(cap);
        }
    }

    /** Level unload: drop the attachment so a new DH texture id is attached fresh. */
    static void forget() {
        sourceColor = 0;
    }

    /** Shader reload: rebuild the program and try again after a failure. */
    public static void release() {
        if (program != 0) {
            GpuResources.deleteProgram(program);
            program = 0;
        }
        freeTargets();
        programSignature = Long.MIN_VALUE;
        failed = false;
        problem = null;
    }

    private static void freeTargets() {
        if (copyTexture != 0) {
            GpuResources.deleteTexture(copyTexture);
            copyTexture = 0;
        }
        if (readFramebuffer != 0) {
            GpuResources.deleteFramebuffer(readFramebuffer);
            readFramebuffer = 0;
        }
        if (copyFramebuffer != 0) {
            GpuResources.deleteFramebuffer(copyFramebuffer);
            copyFramebuffer = 0;
        }
        copyWidth = copyHeight = copyFormat = 0;
        sourceColor = 0;
    }

    /** For the status line. */
    static String describe() {
        if (problem != null) {
            return "surface pass off (" + problem + ")";
        }
        if (LibConfig.dhSurfacePass != null && !LibConfig.dhSurfacePass.get()) {
            return "surface pass off (option)";
        }
        return runs > 0 ? "surface pass ran " + runs + " frames" : "surface pass idle (no surface features)";
    }

    private static final String HEAD = """
            in vec2 v_Uv;
            out vec4 fragColor;
            uniform sampler2D u_Color;
            uniform mat4 u_InvViewProj;
            #define ATMOS_LOD_SURFACE_NO_MATERIAL 1u
            #define ATMOS_LOD_SURFACE_NO_LIGHT 2u
            #define ATMOS_LOD_HOST_DH 1
            struct AtmosLodSurface {
                vec3 position; // camera-relative, blocks
                vec3 normal;   // from the position's screen derivatives, facing the camera
                vec3 colour;   // DH's lit LOD color
                float depth;   // DH window depth
                uint flags;
            };
            """;

    private static final String MAIN_START = """
            void main() {
                vec4 atmosSrc = texture(u_Color, v_Uv);
                float atmosDepth = texture(atmos_DhDepth, v_Uv).r;
                float atmosAxis = atmos_dhDistance(v_Uv);
                // 0.18.0 (COMPAT-010): the position and its derivatives first, for every pixel: after an early return in a
                // neighbor they are undefined, along every silhouette
                vec4 atmosFarH = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 atmosRay = normalize(atmosFarH.xyz / atmosFarH.w);
                vec4 atmosFwdH = u_InvViewProj * vec4(0.0, 0.0, 1.0, 1.0);
                vec3 atmosFwd = normalize(atmosFwdH.xyz / atmosFwdH.w);
                vec3 atmosPos = atmosRay * (min(atmosAxis, 1e6) / max(dot(atmosRay, atmosFwd), 1e-3));
                vec3 atmosN = cross(dFdx(atmosPos), dFdy(atmosPos));
                atmosN = dot(atmosN, atmosN) > 1e-12 ? normalize(atmosN) : vec3(0.0, 1.0, 0.0);
                if (atmosDepth >= 1.0 || atmosAxis > 1e8) {
                    fragColor = atmosSrc;
                    return;
                }
                if (dot(atmosN, atmosPos) > 0.0) {
                    atmosN = -atmosN;
                }
                AtmosLodSurface s = AtmosLodSurface(atmosPos, atmosN, atmosSrc.rgb, atmosDepth,
                        ATMOS_LOD_SURFACE_NO_MATERIAL | ATMOS_LOD_SURFACE_NO_LIGHT);
            """;

    private static final String MAIN_END = """
                fragColor = vec4(s.colour, atmosSrc.a);
            }
            """;
}
