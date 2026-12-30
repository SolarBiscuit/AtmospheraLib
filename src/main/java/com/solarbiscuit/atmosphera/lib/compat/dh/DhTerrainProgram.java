package com.solarbiscuit.atmosphera.lib.compat.dh;

import com.seibel.distanthorizons.api.interfaces.override.rendering.IDhApiShaderProgram;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3f;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.LibConfig;
import com.solarbiscuit.atmosphera.lib.compat.ShaderPackState;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodDraw;
import com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge;
import com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyHostGlsl;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.AtmosGl;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;

import java.lang.reflect.InvocationTargetException;

/**
 * 0.13.0: the family's LOD shading on Distant Horizons. Bound through DH's override API ({@code DhApi.overrides},
 * {@link IDhApiShaderProgram}, the way shader-pack mods replace DH's terrain shader). It is two copies of DH's own
 * terrain program (the class DH
 * itself uses), built while {@link #patchSource} hands DH's shader loader the sources with the family's {@code LOD_*}
 * snippets patched in ({@link DhTextPatch}); one for DH's opaque pass, one for its translucent pass (water), switched by
 * the pass DH draws ({@link #beginPass}, from DhTerrainPassMixin; 0.13.2). Everything else (vertex layout, DH's own
 * uniforms, lightmap and block atlas) stays DH's. Nothing of DH is shipped: the sources are read from DH's jar at run
 * time.
 * <p>
 * DH 3.4.0 draws with a bound override every pass: it asks its own default program, not the override, whether to
 * override ({@code GlDhMetaRenderer.runRenderPassSetup}), and that always says yes. So the decision is made here, at
 * {@link #bind}: the family's shading is used only while {@code dh_terrain_program} is on, no shader pack is active and
 * some LOD feature is active; otherwise every call goes to DH's own terrain program ({@link #dhDefault}), which then
 * draws exactly as without this override. Rebuilt when the set of active LOD features changes (like NeoVoxy's LOD
 * shaders). A failed build logs once and leaves DH's own program in place until the next change. Render thread.
 */
public final class DhTerrainProgram implements IDhApiShaderProgram {
    /** Above DH's default (10): another mod's terrain program at the default priority does not hide this one. */
    private static final int PRIORITY = 20;
    private static final String[] RENDERER_CLASSES = {
            "com.seibel.distanthorizons.common.render.openGl.GlDhTerrainRenderer_forge",
            "com.seibel.distanthorizons.common.render.openGl.GlDhTerrainRenderer"};
    private static final String[] PROGRAM_CLASSES = {
            "com.seibel.distanthorizons.common.render.openGl.terrain.GlDhTerrainShaderProgram_forge",
            "com.seibel.distanthorizons.common.render.openGl.terrain.GlDhTerrainShaderProgram"};

    private static final ThreadLocal<DhTextPatch.Extension> BUILDING = new ThreadLocal<>();
    private static final ThreadLocal<String> PROBLEM = new ThreadLocal<>();

    private static volatile String status = "not bound";
    private static volatile long activeFrame = Long.MIN_VALUE / 2;
    private static volatile boolean featuresChanged = true;
    private static long builds;

    private IDhApiShaderProgram opaque;
    private IDhApiShaderProgram translucent;
    private IDhApiShaderProgram current;
    private int clipOpaque = -1;
    private int clipTranslucent = -1;
    private long builtSignature = Long.MIN_VALUE;
    private long failedSignature = Long.MIN_VALUE;
    private boolean active;
    /** DH's own terrain program while it draws this pass (not active), else null. */
    private IDhApiShaderProgram delegate;
    private static java.lang.reflect.Method defaultGetter;
    private static Object defaultRenderer;
    private static boolean defaultLookupFailed;
    private String timer;
    /** The frame {@link #decide} last ran in (once a frame, not once a buffer). */
    private long decidedFrame = Long.MIN_VALUE;
    /** The frame the LOD-draw actions last ran in. */
    private long beforeFrame = Long.MIN_VALUE;
    /** The pass DH draws next, from {@link #beginPass}; {@link #passHooked} once that has been called. */
    private static volatile boolean passTransparent;
    private static volatile boolean passPending;
    private static volatile boolean passHooked;

    private DhTerrainProgram() {
    }

    /** From {@link DhBridge#init}: a new instance for DH's override binding. */
    static DhTerrainProgram create() {
        AtmosState.addListener((state, tier) -> featuresChanged = true);
        status = "bound, idle";
        return new DhTerrainProgram();
    }

    /** For the status line. */
    public static String status() {
        return status;
    }

    /** True while DH drew its LODs with the family's shading in this frame or the last. */
    public static boolean active() {
        return AtmosClient.frame() - activeFrame <= 1;
    }

    /** The {@code atmos_Lod} frame slot while NeoVoxy does not write it: DH's LODs start at the vanilla distance. */
    public static void writeLod(float[] out) {
        if (!active()) {
            return;
        }
        float vanilla = net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0f;
        out[0] = vanilla;
        out[1] = vanilla;
        out[2] = vanilla;
        out[3] = 1f;
    }

    /**
     * From DhTerrainPassMixin: DH starts drawing a terrain pass. DH sets its terrain program up once for the opaque and
     * the transparent pass (one {@code fillUniformData}, render pass "opaque and transparent") and binds it before every
     * buffer, so the pass is only known from DH's own program's {@code render}.
     */
    public static void beginPass(boolean transparent) {
        passTransparent = transparent;
        passPending = true;
        passHooked = true;
    }

    // ---- DH's shader loader (DhShaderLoadMixin) -----------------------------------------------------------------

    /** From DH's {@code GlShader.loadFile}: the patched terrain source while this class builds a program, else the input. */
    public static String patchSource(String path, String source) {
        DhTextPatch.Extension ext = BUILDING.get();
        if (ext == null || !(DhTextPatch.VERTEX_PATH.equals(path) || DhTextPatch.FRAGMENT_PATH.equals(path))) {
            return source;
        }
        String patched = DhTextPatch.patch(path, source, ext);
        if (patched == null) {
            PROBLEM.set(path + ": " + DhTextPatch.problem(path, source));
            return source;
        }
        if (LibConfig.dumpShaders != null && LibConfig.dumpShaders.get()) {
            dump(path, ext.translucent(), patched);
        }
        return patched;
    }

    private static void dump(String path, boolean translucent, String text) {
        try {
            java.nio.file.Path dir = net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get().resolve("atmosphera-shader-dump");
            java.nio.file.Files.createDirectories(dir);
            String name = "dh_terrain_" + (translucent ? "translucent" : "opaque") + "_" + path.substring(path.lastIndexOf('/') + 1);
            java.nio.file.Files.writeString(dir.resolve(name), text);
        } catch (java.io.IOException | RuntimeException e) {
            // diagnostics only
        }
    }

    // ---- IDhApiShaderProgram ------------------------------------------------------------------------------------

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    /**
     * DH 3.4.0 does not call this on the override (see the class comment); the decision is {@link #decide}, made at
     * {@link #bind}. A DH that does ask gets the same answer through the delegate.
     */
    @Override
    public boolean overrideThisFrame() {
        return true;
    }

    /** Whether the family's shading draws this pass; builds the programs when the LOD features changed. */
    private boolean decide() {
        if (LibConfig.dhTerrainProgram == null || !LibConfig.dhTerrainProgram.get()) {
            status = "off (dh_terrain_program = false)";
            return false;
        }
        if (AtmosState.packActive()) {
            status = "off (shader pack)";
            return false;
        }
        if (!ShaderSnippets.any(AtmosFeature::isActive, ShaderHook.LOD_VERTEX, ShaderHook.LOD_FRAGMENT)) {
            status = "idle (no active LOD feature)";
            return false;
        }
        if (featuresChanged || opaque == null) {
            featuresChanged = false;
            long signature = VoxyBridge.signature();
            if (signature != builtSignature || opaque == null) {
                if (signature == failedSignature) {
                    return false;
                }
                if (!build()) {
                    failedSignature = signature;
                    return false;
                }
                builtSignature = signature;
            }
        }
        if (opaque == null) {
            return false;
        }
        status = "active (build " + builds + ")";
        activeFrame = AtmosClient.frame();
        return true;
    }

    /**
     * DH's own terrain program ({@code GlDhTerrainRenderer.INSTANCE.getTerrainShaderProgram()}), what DH draws with when
     * nothing overrides it. Null if DH's renderer is not reachable (then nothing can stand in for this override).
     */
    private static IDhApiShaderProgram dhDefault() {
        try {
            if (defaultGetter == null) {
                if (defaultLookupFailed) {
                    return null;
                }
                for (String name : RENDERER_CLASSES) {
                    try {
                        Class<?> type = Class.forName(name);
                        defaultRenderer = type.getField("INSTANCE").get(null);
                        defaultGetter = type.getMethod("getTerrainShaderProgram");
                        break;
                    } catch (ClassNotFoundException e) {
                        // the next name
                    }
                }
                if (defaultGetter == null) {
                    throw new ClassNotFoundException(String.join(", ", RENDERER_CLASSES));
                }
            }
            return (IDhApiShaderProgram) defaultGetter.invoke(defaultRenderer);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            if (!defaultLookupFailed) {
                defaultLookupFailed = true;
                defaultGetter = null;
                AtmospheraLib.LOGGER.error("[Atmosphera] Distant Horizons' own terrain program is not reachable ({}); "
                        + "its LODs can only be drawn with the family's shading", e.toString());
            }
            return null;
        }
    }

    /** The program DH's calls go to this pass. */
    private IDhApiShaderProgram target() {
        return active ? current : delegate;
    }

    @Override
    public int getId() {
        IDhApiShaderProgram program = target();
        if (program == null) {
            program = opaque != null ? opaque : dhDefault();
        }
        return program == null ? 0 : program.getId();
    }

    @Override
    public void free() {
        // 0.18.0 (COMPAT-020): a bind after this decides and builds anew; it used the programs just freed
        endTimer();
        freePrograms();
        active = false;
        delegate = null;
        decidedFrame = Long.MIN_VALUE;
        beforeFrame = Long.MIN_VALUE;
        builtSignature = Long.MIN_VALUE;
    }

    /**
     * DH binds the program of the frame once in its pass set-up and again before every buffer it draws. The decision
     * ({@link #decide}) is made once a frame; the program follows the pass (opaque or translucent: {@link #beginPass}, or
     * the blend state DH sets for the pass if that hook is missing); the LOD-draw actions and the GPU timer run once a
     * pass.
     */
    @Override
    public void bind() {
        if (AtmosClient.stopped()) {
            // 0.17.9 (COMPAT-002): the family's programs are freed; DH draws its own until the game closes
            IDhApiShaderProgram fallback = dhDefault();
            if (fallback != null && fallback != this) {
                fallback.bind();
            }
            return;
        }
        long frame = AtmosClient.frame();
        if (frame != decidedFrame) {
            decidedFrame = frame;
            active = decide();
            IDhApiShaderProgram own = active ? null : dhDefault();
            if (!active && own == null && opaque != null) {
                // No DH program to fall back on: the family's shading is the only way to draw. 0.18.0 (COMPAT-007): found out
                // before the frame's first buffer (that frame had no LODs), and atmos_Lod says that it draws
                active = true;
                activeFrame = frame;
            }
            if (passHooked) {
                // DH's set-up comes before the frame's first pass, the opaque one
                passTransparent = false;
            }
            if (active) {
                delegate = null;
            } else {
                current = null;
                endTimer();
                delegate = own;
            }
        }
        if (!active) {
            if (delegate != null) {
                delegate.bind();
            }
            return;
        }
        boolean transparent = passHooked ? passTransparent : GL11C.glIsEnabled(GL11C.GL_BLEND);
        IDhApiShaderProgram wanted = transparent ? translucent : opaque;
        wanted.bind();
        if (wanted != current || passPending || frame != beforeFrame) {
            passPending = false;
            beforeFrame = frame;
            current = wanted;
            startTimer(transparent ? "dh_lod_translucent" : "dh_lod_opaque");
            LodDraw.before();
        }
    }

    private void startTimer(String name) {
        if (name.equals(timer)) {
            return;
        }
        endTimer();
        timer = name;
        GpuTimers.begin(timer);
    }

    private void endTimer() {
        if (timer != null) {
            GpuTimers.end(timer);
            timer = null;
        }
    }

    @Override
    public void unbind() {
        endTimer();
        IDhApiShaderProgram program = target();
        if (program != null) {
            program.unbind();
        }
        if (active && !AtmosClient.stopped()) {
            AtmosGl.restoreTrackedUnits(); // 0.24.0 (LB-16): NeoVoxy clears the units after its LODs, DH does not
        }
    }

    /**
     * DH fills the uniforms in its pass set-up (twice: on the injector's override and on the program of the frame, both
     * this one), then draws the opaque and the transparent pass without filling them again: both programs get them.
     */
    @Override
    public void fillUniformData(DhApiRenderParam param) {
        if (param == null) {
            return;
        }
        if (!active) {
            if (delegate != null) {
                delegate.fillUniformData(param);
            }
            return;
        }
        fill(translucent, clipTranslucent, param);
        fill(opaque, clipOpaque, param);
        if (current != null && current != opaque) {
            current.bind();
        }
    }

    private static final float[] CLIP = new float[4];

    private static void fill(IDhApiShaderProgram program, int clip, DhApiRenderParam param) {
        program.bind();
        program.fillUniformData(param);
        if (clip >= 0) {
            // 0.24.0 (LB-20): the planes and the direction of the projection DH draws with, as the haze and the shafts read them
            DhBridge.DEPTH.write(CLIP);
            GL20C.glUniform3f(clip, CLIP[0], CLIP[1], CLIP[3]);
        }
    }

    @Override
    public void setModelOffsetPos(DhApiVec3f pos) {
        IDhApiShaderProgram program = target();
        if (program != null) {
            program.setModelOffsetPos(pos);
        }
    }

    @Override
    public void bindVertexBuffer(int vbo) {
        IDhApiShaderProgram program = target();
        if (program != null) {
            program.bindVertexBuffer(vbo);
        }
    }

    // ---- build --------------------------------------------------------------------------------------------------

    private boolean build() {
        freePrograms();
        try {
            int[] words = materialWords();
            String common = VoxyHostGlsl.common(AtmosState.current());
            String vertex = VoxyHostGlsl.vertex();
            String fragment = VoxyHostGlsl.fragment();
            opaque = construct(new DhTextPatch.Extension(common, vertex, fragment, words, false));
            translucent = construct(new DhTextPatch.Extension(common, vertex, fragment, words, true));
            clipOpaque = GL20C.glGetUniformLocation(opaque.getId(), "atmosDhClip");
            clipTranslucent = GL20C.glGetUniformLocation(translucent.getId(), "atmosDhClip");
            builds++;
            AtmospheraLib.LOGGER.info("[Atmosphera] Distant Horizons terrain program built with the LOD shading (build {})", builds);
            return true;
        } catch (Throwable t) {
            freePrograms();
            Throwable cause = t instanceof InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : t;
            String message = String.valueOf(cause);
            status = "failed: " + (message.length() > 200 ? message.substring(0, 200) + "..." : message);
            AtmospheraLib.LOGGER.error("[Atmosphera] Distant Horizons terrain program could not be built; DH keeps its own "
                    + "terrain shader until the LOD features change", cause);
            return false;
        }
    }

    private void freePrograms() {
        IDhApiShaderProgram a = opaque;
        IDhApiShaderProgram b = translucent;
        opaque = null;
        translucent = null;
        current = null;
        for (IDhApiShaderProgram p : new IDhApiShaderProgram[]{a, b}) {
            if (p != null) {
                try {
                    p.free();
                } catch (RuntimeException e) {
                    // already gone with the GL context
                }
            }
        }
    }

    private static IDhApiShaderProgram construct(DhTextPatch.Extension ext) throws ReflectiveOperationException {
        Class<?> type = programClass();
        BUILDING.set(ext);
        PROBLEM.remove();
        try {
            Object made = type.getConstructor().newInstance();
            IDhApiShaderProgram program = (IDhApiShaderProgram) made;
            String problem = PROBLEM.get();
            if (problem != null) {
                program.free();
                throw new IllegalStateException("DH terrain shader not patchable: " + problem);
            }
            return program;
        } finally {
            BUILDING.remove();
            PROBLEM.remove();
        }
    }

    private static Class<?> programClass() throws ClassNotFoundException {
        for (String name : PROGRAM_CLASSES) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException e) {
                // the next name
            }
        }
        throw new ClassNotFoundException("DH terrain shader program (" + String.join(", ", PROGRAM_CLASSES) + ")");
    }

    /**
     * Material words for DH's block materials (EDhApiBlockMaterial ids 0-15) from a block that stands for each, through
     * the same per-block-state words NeoVoxy gets ({@link VoxyBridge#materialBitsFor}).
     */
    static int[] materialWords() {
        BlockState[] stand = {
                Blocks.AIR.defaultBlockState(),          // 0 UNKNOWN
                Blocks.OAK_LEAVES.defaultBlockState(),   // 1 LEAVES
                Blocks.STONE.defaultBlockState(),        // 2 STONE
                Blocks.OAK_LOG.defaultBlockState(),      // 3 WOOD
                Blocks.IRON_BLOCK.defaultBlockState(),   // 4 METAL
                Blocks.DIRT.defaultBlockState(),         // 5 DIRT
                Blocks.LAVA.defaultBlockState(),         // 6 LAVA
                Blocks.DEEPSLATE.defaultBlockState(),    // 7 DEEPSLATE
                Blocks.SNOW_BLOCK.defaultBlockState(),   // 8 SNOW
                Blocks.SAND.defaultBlockState(),         // 9 SAND
                Blocks.TERRACOTTA.defaultBlockState(),   // 10 TERRACOTTA
                Blocks.NETHERRACK.defaultBlockState(),   // 11 NETHER_STONE
                Blocks.WATER.defaultBlockState(),        // 12 WATER
                Blocks.GRASS_BLOCK.defaultBlockState(),  // 13 GRASS
                Blocks.AIR.defaultBlockState(),          // 14 AIR
                Blocks.GLOWSTONE.defaultBlockState()};   // 15 ILLUMINATED
        int[] words = new int[16];
        for (int i = 0; i < 16; i++) {
            words[i] = VoxyBridge.materialBitsFor(stand[i]);
        }
        return words;
    }
}
