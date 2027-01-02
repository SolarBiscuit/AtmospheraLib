package com.solarbiscuit.atmosphera.lib.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.solarbiscuit.atmosphera.lib.wind.Wind;
import com.solarbiscuit.atmosphera.lib.wind.WindVector;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL31C;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The {@code AtmosFrame} std140 uniform block shared by every patched program: one small buffer, written once per
 * frame, bound at a high binding point so it never collides with other mods' blocks.
 * <p>
 * The first slots are the library's own (time, camera, wind, sun, fog, sky, screen, projection, flags). Feature mods
 * add vec4 slots with {@link #vec4} during mod construction; the layout is fixed at client setup.
 * Render thread only (except registration).
 */
public final class FrameUniforms {
    /** Fills one vec4 slot; called on the render thread once per frame. */
    @FunctionalInterface
    public interface Vec4Source {
        void write(float[] out);
    }

    /** {@code feature} null: written every frame; otherwise zeros while that feature is inactive (0.4.0). */
    private record Slot(String name, String comment, Vec4Source source,
                        com.solarbiscuit.atmosphera.lib.feature.AtmosFeature feature) {
    }

    /** World positions are wrapped at this period so they stay precise in a float. */
    public static final double WRAP = 4096.0;
    /**
     * 0.4.0: 128 vec4 = 2 KB per frame (was 32). std140 blocks may hold at least 16 KB
     * ({@code GL_MAX_UNIFORM_BLOCK_SIZE}), so this stays far inside every driver's limit.
     */
    public static final int MAX_SLOTS = 128;

    private static final List<Slot> SLOTS = new ArrayList<>();
    private static List<Slot> frozen;
    /** The library's own slots, always the first ones. */
    private static final int OWN_SLOTS;

    private static int buffer;
    private static volatile int binding = -1;
    private static volatile boolean warnedOffThread;
    private static FloatBuffer staging;
    /** 0.19.0: what the buffer holds, slot by slot: a vec4 is sent again only when it differs. */
    private static final float[] SENT = new float[MAX_SLOTS * 4];
    /**
     * 0.19.0: the slots that change within a frame: the fog color, the projection (known at the first terrain pass) and the
     * scene copies' flags (after the copy). Written once a frame, they held the last frame's values: with LODs the depth terms,
     * and in every setup the flags. Numbers instead of names: looked at in every terrain pass.
     */
    private static final int[] WITHIN_FRAME;
    /** One vec4 for {@link #rewrite} (0.11.7). */
    private static FloatBuffer single;
    private static final float[] SCRATCH = new float[4];
    private static final WindVector WIND = new WindVector();
    private static long lastFrame = -1;
    private static float m22;
    private static float m32;
    //atmos_Lod writer, set by compat.voxy.VoxyBridge while LODs draw Atmosphera shading (the slot stays zero otherwise)
    private static volatile Vec4Source lodSource;

    static {
        lib("atmos_Time", "x: real seconds (wraps hourly), y: world seconds (smoothed AtmosClock, pauses with the game), z: day fraction, w: rain", FrameUniforms::writeTime);
        lib("atmos_CameraPos", "xyz: camera position wrapped at 4096, w: thunder", FrameUniforms::writeCamera);
        lib("atmos_Wind", "xy: direction, z: strength 0..1, w: gust 0..1", FrameUniforms::writeWind);
        lib("atmos_SunDir", "xyz: direction towards the sun (world), w: sky brightness 0..1", FrameUniforms::writeSun);
        lib("atmos_FogColor", "rgba: current shader fog color", out -> {
            float[] fog = RenderSystem.getShaderFogColor();
            out[0] = fog[0];
            out[1] = fog[1];
            out[2] = fog[2];
            out[3] = fog[3];
        });
        lib("atmos_SkyColor", "rgb: sky color at the camera", FrameUniforms::writeSky);
        lib("atmos_SunColor", "rgb: sunlight color at the camera from the sky mod (1 = noon sun), w: 1 when modeled (0.10.1)",
                FrameUniforms::writeSunColor);
        lib("atmos_SunDisc", "x: the drawn sun's angular radius in radians (0.15.0, for atmos_sunMirror), y: 1 = golden sun (0.17.8), z: 1 = the light of SunLook, not the classic disc (0.22.0)",
                out -> {
                    out[0] = com.solarbiscuit.atmosphera.lib.world.SkySource.sunRadius();
                    out[1] = com.solarbiscuit.atmosphera.lib.world.SkySource.goldenSun() ? 1f : 0f;
                    out[2] = com.solarbiscuit.atmosphera.lib.world.SunLook.style()
                            == com.solarbiscuit.atmosphera.lib.world.SunLook.Style.CLASSIC ? 0f : 1f;
                });
        lib("atmos_SunTint", "rgb: the drawn sun's color, largest channel 1, w: its disc's light, 1 = white (0.22.0, SunLook)", out -> {
            for (int i = 0; i < 3; i++) {
                out[i] = com.solarbiscuit.atmosphera.lib.world.SunLook.tint(i);
            }
            out[3] = com.solarbiscuit.atmosphera.lib.world.SunLook.core();
        });
        lib("atmos_Screen", "x: 1/width, y: 1/height, z: width, w: height", out -> {
            var target = Minecraft.getInstance().getMainRenderTarget();
            out[0] = 1f / Math.max(1, target.width);
            out[1] = 1f / Math.max(1, target.height);
            out[2] = target.width;
            out[3] = target.height;
        });
        lib("atmos_Proj", "x: proj[2][2], y: proj[3][2] (for atmos_linearDepth)", out -> {
            out[0] = m22;
            out[1] = m32;
            out[2] = 0f;
            out[3] = 0f;
        });
        lib("atmos_Flags", "x: scene depth valid, y: scene color valid, z: camera in water, w: camera in lava", FrameUniforms::writeFlags);
        lib("atmos_WindAxes", "travel weights of the wind along +x, -x, +z, -z (max(+-dir, 0)^2, sum 1); per frame, not per position (0.4.0)",
                FrameUniforms::writeWindAxes);
        lib("atmos_Column", "column field: x window size (0 = off), y min build height, zw window center minus camera (0.5.0)",
                com.solarbiscuit.atmosphera.lib.world.ColumnFieldShader::writeSlot);
        lib("atmos_SkyView", "sky view map (0.8.0): x 1 while the sky mod publishes its map (world.SkyView)",
                com.solarbiscuit.atmosphera.lib.world.SkyView::writeSlot);
        lib("atmos_CloudShadow", "cloud shadows (0.23.6): xy the camera's place in their map, z 1 / the map's size (blocks), w strength, 0 = none (world.CloudShadowShader)",
                com.solarbiscuit.atmosphera.lib.world.CloudCover::writePlace);
        lib("atmos_CloudShadow2", "cloud shadows (0.23.6): x the clouds' base over the camera, yz blocks sideways per block of height, w 1 / the clouds' depth",
                com.solarbiscuit.atmosphera.lib.world.CloudCover::writeRay);
        lib("atmos_Dh", "Distant Horizons (0.7.0): x near plane, y far plane (blocks), z 1 while DH draws LODs, w 1 = depth reversed (compat.dh.DhDepth)",
                out -> com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge.writeSlot(out, lastFrame));
        lib("atmos_Lod", "x: LOD transition start, y: transition end (blocks from the camera), z: vanilla render distance (blocks), w: 1 while Voxy LODs draw Atmosphera shading", out -> {
            Vec4Source source = lodSource;
            if (source != null) {
                source.write(out);
            }
        });
        lib("atmos_LodTerrain", "LOD terrain field (0.12.1): xy uploaded window center corner minus camera (blocks), z center texel (x & 255) + 256 * (z & 255), w 1 while live (world.LodTerrain)",
                com.solarbiscuit.atmosphera.lib.world.LodTerrain::writeSlot);
        WITHIN_FRAME = new int[] {slot("atmos_FogColor"), slot("atmos_Proj"), slot("atmos_Flags")};
        OWN_SLOTS = SLOTS.size();
    }

    private static int slot(String name) {
        List<Slot> slots = frozen != null ? frozen : SLOTS;
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** 0.19.0: whether some mod registered this slot ({@code torrente_Absorb}: Torrente is here). After setup. */
    public static synchronized boolean hasSlot(String glslName) {
        return slot(glslName) >= 0;
    }

    /** Writer of the {@code atmos_Lod} slot (compat.voxy.VoxyBridge); null leaves it zero. */
    public static void setLodSource(Vec4Source source) {
        lodSource = source;
    }

    private FrameUniforms() {
    }

    private static void lib(String name, String comment, Vec4Source source) {
        SLOTS.add(new Slot(name, comment, source, null));
    }

    /**
     * Adds a vec4 to the AtmosFrame block. {@code glslName} must be unique, for example {@code torrente_WaterColor}.
     * The source is called once per frame even when the owning feature is off, so keep it cheap.
     */
    public static void vec4(String glslName, String comment, Vec4Source source) {
        vec4(null, glslName, comment, source);
    }

    /**
     * Like {@link #vec4(String, String, Vec4Source)}, but the source runs only while {@code feature} is active; the slot
     * holds zeros otherwise (0.4.0). Snippets of an inactive feature are not compiled in, so nothing reads them.
     */
    public static synchronized void vec4(com.solarbiscuit.atmosphera.lib.feature.AtmosFeature feature, String glslName,
                                         String comment, Vec4Source source) {
        if (frozen != null) {
            throw new IllegalStateException("Atmosphera frame uniforms must be registered during mod construction");
        }
        if (SLOTS.size() >= MAX_SLOTS) {
            throw new IllegalStateException("AtmosFrame is full (" + MAX_SLOTS + " vec4 slots)");
        }
        for (Slot slot : SLOTS) {
            if (slot.name().equals(glslName)) {
                throw new IllegalArgumentException("Duplicate AtmosFrame member " + glslName);
            }
        }
        SLOTS.add(new Slot(glslName, comment, source, feature));
    }

    public static synchronized void freeze() {
        if (frozen == null) {
            frozen = com.solarbiscuit.atmosphera.lib.util.LoadOrder.fixed(SLOTS, OWN_SLOTS, Slot::name);
        }
    }

    public static int slotCount() {
        return frozen != null ? frozen.size() : SLOTS.size();
    }

    /** GLSL declaration of the block (identical in both stages). */
    public static synchronized String glslBlock() {
        return glslBlock("layout(std140)");
    }

    /**
     * The block with an explicit binding, for GL 4.2+ programs that never call glUniformBlockBinding (Voxy's LOD
     * shaders). The buffer stays bound at {@link #binding()} after {@link #update}. Render thread.
     */
    public static synchronized String glslBlockWithBinding() {
        return glslBlock("layout(std140, binding = " + binding() + ")");
    }

    private static String glslBlock(String layout) {
        freeze();
        StringBuilder out = new StringBuilder(layout).append(" uniform AtmosFrame {\n");
        for (Slot slot : frozen) {
            out.append("    vec4 ").append(slot.name()).append("; // ").append(slot.comment()).append('\n');
        }
        // atmos_Time.x and .y wrap at 3600 s: a rate applied to them must be a whole number of cycles per hour,
        // n * ATMOS_HOUR_CYCLE (2 pi / 3600), or the animation jumps at the wrap (0.3.22).
        return out.append("};\n#ifndef ATMOS_HOUR_CYCLE\n#define ATMOS_HOUR_CYCLE 0.0017453293\n#endif\n").toString();
    }

    /**
     * Binding point the AtmosFrame block of every patched program is attached to. Render thread; read once (primed
     * when the NeoVoxy extension registers, see {@code NativeVoxyBackend}).
     * <p>
     * 0.13.10: never a GL call off the render thread. LWJGL aborts the whole process for a GL call on a thread without a
     * context (no crash report, no hs_err): NeoVoxy 1.45.1/1.45.2 read the extension's {@code glslCommon} on its model
     * bake thread on join, before any world frame had read this value. Off the render thread an unread value answers
     * 35 (the GL 4.x minimum of GL_MAX_UNIFORM_BUFFER_BINDINGS, 36, minus 1) and is not stored.
     */
    public static int binding() {
        int b = binding;
        if (b >= 0) {
            return b;
        }
        if (!RenderSystem.isOnRenderThread()) {
            if (!warnedOffThread) {
                warnedOffThread = true;
                com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.warn(
                        "AtmosFrame binding asked off the render thread ({}) before it was read; answering 35 without GL",
                        Thread.currentThread().getName());
            }
            return 35;
        }
        b = Math.max(0, GL11C.glGetInteger(GL31C.GL_MAX_UNIFORM_BUFFER_BINDINGS) - 1);
        binding = b;
        return b;
    }

    /**
     * Remembers the terrain projection's depth terms (needed by atmos_linearDepth). Called per terrain pass.
     * 0.17.6: the terms of the untilted projection, {@link #depthM22} and {@link #depthM32}, not the matrix's own.
     */
    public static void setProjection(Matrix4fc projection) {
        m22 = depthM22(projection);
        m32 = depthM32(projection);
    }

    /**
     * proj[2][2] for {@code linear depth = m32 / (ndc z + m22)} (0.17.6). Vanilla multiplies the damage tilt (bobHurt, up
     * to 14 degrees), view bobbing and the nausea warp into the projection matrix (perspective * M: M turns view space first).
     * The matrix's own m22 is then the perspective's m22 times the cosine of the tilt, and the depth worked out from it
     * is wrong past a few blocks at the peak of a hit (garbage beyond about 3 blocks at 14 degrees): Lumis's shafts drew
     * white edge lines, and the water and rain depth fades jumped. With P = perspective * M (M affine, no z
     * translation in vanilla), the z row is m22 * a + (0, 0, 0, m32) and the w row is -a, where a is M's third row;
     * so m22 = -(z row . w row) / |w row|^2 over xyz. Equal to {@code projection.m22()} for an untilted matrix
     * (an orthographic one, with no w row to read, is returned as it is).
     */
    public static float depthM22(Matrix4fc projection) {
        float wx = projection.m03(), wy = projection.m13(), wz = projection.m23();
        float ww = wx * wx + wy * wy + wz * wz;
        if (ww < 1e-12f) {
            return projection.m22();
        }
        return -(projection.m02() * wx + projection.m12() * wy + projection.m22() * wz) / ww;
    }

    /** proj[3][2] of the untilted projection (0.17.6, see {@link #depthM22}): the z row's w less m22 times a's w. */
    public static float depthM32(Matrix4fc projection) {
        return projection.m32() + depthM22(projection) * projection.m33();
    }

    /** The far clip distance of a perspective projection, tilted or not (0.17.6): m32 / (m22 + 1) of the untilted terms. */
    public static float farPlane(Matrix4fc projection) {
        return depthM32(projection) / (depthM22(projection) + 1f);
    }

    /**
     * Writes and binds the block once per frame. Later calls in the same frame bind it, and since 0.19.0 send the few slots
     * that changed since ({@link #WITHIN_FRAME}); mostly none did.
     */
    public static void update(long frame) {
        if (com.solarbiscuit.atmosphera.lib.client.AtmosClient.stopped()) {
            return; // 0.17.9 (COMPAT-001/002, MIXOPT-008): no new UBO after shutdown freed it
        }
        if (frame == lastFrame && buffer != 0) {
            GlCalls.bindBufferBase(GL31C.GL_UNIFORM_BUFFER, binding(), buffer);
            for (int i : WITHIN_FRAME) {
                send(i, frozen.get(i));
            }
            GlCalls.bindBuffer(GL31C.GL_UNIFORM_BUFFER, 0);
            return;
        }
        lastFrame = frame;
        GlslVersion.terrainFrame();
        List<Slot> slots = frozen;
        if (slots == null) {
            return;
        }
        if (buffer == 0) {
            if (staging == null) {
                staging = NativeMemory.allocFloat(slots.size() * 4); // first: without it a buffer alone failed every frame
            }
            buffer = GpuResources.buffer("AtmosFrame UBO");
            GlCalls.bindBuffer(GL31C.GL_UNIFORM_BUFFER, buffer);
            GlCalls.bufferData(GL31C.GL_UNIFORM_BUFFER, slots.size() * 16L, GL15C.GL_DYNAMIC_DRAW);
            GlCalls.bindBuffer(GL31C.GL_UNIFORM_BUFFER, 0);
        }
        staging.clear();
        for (int i = 0, n = slots.size(); i < n; i++) { // 0.17.2 (LB-8): no iterator per frame
            Slot slot = slots.get(i);
            write(slot);
            take(i);
            staging.put(SCRATCH);
        }
        staging.flip();
        // 0.18.0 (GPU-011): glBindBufferBase binds the generic target too, so it comes first and the target ends at 0
        GlCalls.bindBufferBase(GL31C.GL_UNIFORM_BUFFER, binding(), buffer);
        GlCalls.bufferSubData(GL31C.GL_UNIFORM_BUFFER, 0L, staging);
        GlCalls.bindBuffer(GL31C.GL_UNIFORM_BUFFER, 0);
    }

    private static final java.util.Set<String> BROKEN = new java.util.HashSet<>();

    /** One slot's present value into {@link #SCRATCH}. */
    private static void write(Slot slot) {
        SCRATCH[0] = SCRATCH[1] = SCRATCH[2] = SCRATCH[3] = 0f;
        if (slot.feature() != null && !slot.feature().isActive()) {
            return;
        }
        try {
            slot.source().write(SCRATCH);
        } catch (RuntimeException | LinkageError e) {
            // A broken source must not take terrain rendering down; its slot is zero (0.18.0: also what it had
            // written before it failed), and the log says so once.
            SCRATCH[0] = SCRATCH[1] = SCRATCH[2] = SCRATCH[3] = 0f;
            if (BROKEN.add(slot.name())) {
                com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.error("AtmosFrame: {} could not be written; it reads 0",
                        slot.name(), e);
            }
        }
    }

    /** Notes {@link #SCRATCH} as what slot {@code i} holds; false when it held that already. */
    private static boolean take(int i) {
        return take(SENT, i, SCRATCH);
    }

    static boolean take(float[] sent, int slot, float[] now) {
        boolean changed = false;
        for (int c = 0; c < 4; c++) {
            int at = slot * 4 + c;
            // the bits, not the values: a NaN differs from itself and would be sent in every pass
            if (Float.floatToRawIntBits(sent[at]) != Float.floatToRawIntBits(now[c])) {
                sent[at] = now[c];
                changed = true;
            }
        }
        return changed;
    }

    /** Sends slot {@code i} if its value changed. The block is bound. */
    private static void send(int i, Slot slot) {
        write(slot);
        if (!take(i)) {
            return;
        }
        if (single == null) {
            single = NativeMemory.allocFloat(4);
        }
        single.clear();
        single.put(SCRATCH).flip();
        GlCalls.bufferSubData(GL31C.GL_UNIFORM_BUFFER, i * 16L, single);
    }

    /**
     * Re-runs the writer of one slot and re-uploads only that vec4 (0.11.7), for a step that changes its own state after
     * this frame's {@link #update} (a {@code BEFORE_TRANSLUCENT} pass that scrolls a grid, for example). No other writer
     * runs again: some count frames or pick per-frame state. Draws already issued keep the values they were given; later
     * draws see the new one. Does nothing before the first update, for an unknown name or while the slot's feature is
     * inactive (the slot already holds zeros). Render thread.
     */
    public static void rewrite(String glslName) {
        List<Slot> slots = frozen;
        if (slots == null || buffer == 0) {
            return;
        }
        int i = slot(glslName);
        if (i < 0) {
            return;
        }
        GlCalls.bindBufferBase(GL31C.GL_UNIFORM_BUFFER, binding(), buffer);
        send(i, slots.get(i));
        GlCalls.bindBuffer(GL31C.GL_UNIFORM_BUFFER, 0);
    }

    public static void delete() {
        if (buffer != 0) {
            GpuResources.deleteBuffer(buffer);
            buffer = 0;
        }
        if (staging != null) {
            NativeMemory.free(staging);
            staging = null;
        }
        if (single != null) {
            NativeMemory.free(single);
            single = null;
        }
        lastFrame = -1;
    }

    private static float partialTick() {
        return Minecraft.getInstance().getFrameTime();
    }

    /** The part of the day gone, 0 to 1; 0.19.2 (CN-LIB-1): for a day time below 0 too (an edited save, another mod). */
    static float dayFraction(long dayTime) {
        return (float) (Math.floorMod(dayTime, 24000L) / 24000.0);
    }

    private static void writeTime(float[] out) {
        ClientLevel level = Minecraft.getInstance().level;
        out[0] = (float) ((System.nanoTime() / 1.0e9) % 3600.0);
        if (level != null) {
            float partial = partialTick();
            // Smoothed world clock: raw game time races when an integrated server catches up (see AtmosClock).
            out[1] = (float) (com.solarbiscuit.atmosphera.lib.wind.AtmosClock.worldSeconds(level, partial) % 3600.0);
            out[2] = dayFraction(level.getDayTime());
            out[3] = level.getRainLevel(partial);
            double held = com.solarbiscuit.atmosphera.lib.wind.AtmosClock.overrideSeconds();
            if (!Double.isNaN(held)) {
                // Dev clock override (AtmosClock holds the world clock too, 0.6.1).
                out[0] = (float) held;
                out[1] = (float) held;
            }
        }
    }

    private static void writeCamera(float[] out) {
        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 pos = camera.getPosition();
        out[0] = (float) (pos.x - Math.floor(pos.x / WRAP) * WRAP);
        out[1] = (float) pos.y;
        out[2] = (float) (pos.z - Math.floor(pos.z / WRAP) * WRAP);
        ClientLevel level = Minecraft.getInstance().level;
        out[3] = level != null ? level.getThunderLevel(partialTick()) : 0f;
    }

    private static void writeWind(float[] out) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        Wind.global(level, partialTick(), WIND);
        out[0] = WIND.dirX;
        out[1] = WIND.dirZ;
        out[2] = WIND.strength;
        out[3] = WIND.gust;
    }

    /**
     * Gale's gale_axisWeights, once per frame on the CPU (audit R3). Reuses the wind that atmos_Wind (the slot before)
     * just sampled, so both slots see the same direction.
     */
    private static void writeWindAxes(float[] out) {
        if (Minecraft.getInstance().level == null) {
            return;
        }
        axisWeights(WIND.dirX, WIND.dirZ, out);
    }

    /** The four travel weights of a wind direction: max(+-x, 0)^2, max(+-z, 0)^2, normalized to sum 1. */
    public static void axisWeights(float dirX, float dirZ, float[] out) {
        float px = Math.max(dirX, 0f), nx = Math.max(-dirX, 0f), pz = Math.max(dirZ, 0f), nz = Math.max(-dirZ, 0f);
        px *= px;
        nx *= nx;
        pz *= pz;
        nz *= nz;
        float sum = Math.max(px + nx + pz + nz, 1e-4f);
        out[0] = px / sum;
        out[1] = nx / sum;
        out[2] = pz / sum;
        out[3] = nz / sum;
    }

    private static void writeSun(float[] out) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        float partial = partialTick();
        // 0.5.0: the drawn sun (Nuit API v3) when a skybox moves it, else vanilla's path (same values as before).
        com.solarbiscuit.atmosphera.lib.world.SunSource.update(level, partial);
        com.solarbiscuit.atmosphera.lib.world.SunLook.update((float) Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().y);
        out[0] = com.solarbiscuit.atmosphera.lib.world.SunSource.dirX();
        out[1] = com.solarbiscuit.atmosphera.lib.world.SunSource.dirY();
        out[2] = com.solarbiscuit.atmosphera.lib.world.SunSource.dirZ();
        out[3] = sunBrightness(level.getSkyDarken(partial));
    }

    /**
     * 0.17.9 (deep-dive GPU-000): {@code atmos_SunDir.w}, the sky brightness 0..1. The one-argument
     * {@code ClientLevel.getSkyDarken(float)} already returns brightness, 0.2 at midnight to 1 at noon (rain and thunder
     * lower it); until 0.17.9 this slot held {@code 1 - that / 15}, 0.93..0.99 and brighter at night.
     */
    public static float sunBrightness(float skyBrightness) {
        if (!(skyBrightness == skyBrightness)) {
            return 1f;
        }
        return Math.max(0f, Math.min(1f, skyBrightness));
    }

    /** 0.10.1: the sky mod's sunlight color at the camera (white with w = 0 when no sky mod models it). */
    private static void writeSunColor(float[] out) {
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        if (com.solarbiscuit.atmosphera.lib.world.SkySource.sunColor((float) camera.getPosition().y, out)) {
            out[3] = 1f;
            return;
        }
        out[0] = 1f;
        out[1] = 1f;
        out[2] = 1f;
        out[3] = 0f;
    }

    private static void writeSky(float[] out) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        // 0.7.2: the drawn sky's color when a sky mod draws it (world.SkySource).
        if (com.solarbiscuit.atmosphera.lib.world.SkySource.skyColor(out)) {
            out[3] = 1f;
            return;
        }
        Vec3 sky = level.getSkyColor(Minecraft.getInstance().gameRenderer.getMainCamera().getPosition(), partialTick());
        out[0] = (float) sky.x;
        out[1] = (float) sky.y;
        out[2] = (float) sky.z;
        out[3] = 1f;
    }

    private static void writeFlags(float[] out) {
        out[0] = SceneTextures.isDepthValid() ? 1f : 0f;
        out[1] = SceneTextures.isColorValid() ? 1f : 0f;
        FogType fog = com.solarbiscuit.atmosphera.lib.client.CameraFluid.get();
        out[2] = fog == FogType.WATER ? 1f : 0f;
        out[3] = fog == FogType.LAVA ? 1f : 0f;
    }
}
