package com.solarbiscuit.atmosphera.lib.compat.voxy;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.LibConfig;
import com.solarbiscuit.atmosphera.lib.compat.AtmosCompat;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodFogChain;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodUnits;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.mesh.BlockMeshHook;
import com.solarbiscuit.atmosphera.lib.mesh.MeshHooks;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.List;
import java.util.Set;

/**
 * Atmosphera on Voxy LOD terrain: Torrente's water shading and Gale's sway continue past the vanilla render distance,
 * from the same snippets Xenon runs, so the boundary between vanilla chunks and LODs has one look.
 * <p>
 * Backends: {@link NativeVoxyBackend} (NeoVoxy's {@code LodShaderExtensions} API, everything) and
 * {@link TextPatchVoxyBackend} (any Voxy whose LOD shaders carry the expected anchors, for example the official Voxy;
 * fewer capabilities). Chosen once at client setup from the {@code voxy_backend} option. Both run without shader packs
 * only: under a pack Atmosphera's terrain features and Voxy's own LOD shading are off.
 */
public final class VoxyBridge {
    public enum Mode { AUTO, NATIVE, TEXT_PATCH, OFF }

    /** NeoVoxy material word: Atmosphera material bits in 0-4, {@link BlockMeshHook#lodShape} anchor in 8-9. */
    public static final int WORD_ANCHOR_SHIFT = 8;
    /** NeoVoxy material word: never merge this model's LOD quads (LodShaderExtensions.MATERIAL_UNMERGED). */
    public static final int WORD_UNMERGED = 1 << 10;

    interface Backend {
        String name();

        void requestShaderRebuild(String reason);

        float fadeStart();

        float fadeEnd();

        float vanillaDistance();

        /** 0.12.0: how far LOD terrain reaches (blocks), 0 when unknown (NeoVoxy before API 5, text patch). */
        default float farDistance() {
            return 0f;
        }
    }

    private static volatile Backend backend;
    private static String status = "not initialized";
    private static long signature;
    private static final float[] LOD = new float[4];

    private VoxyBridge() {
    }

    /**
     * A feature mod's handler for NeoVoxy's distant light emitters (NeoVoxy API 3, 1.43.7+): NeoVoxy reports, per built
     * LOD section, the voxels whose {@link #emitterWordFor} word is not 0. Register with {@link #setLodEmitters}.
     */
    public interface LodEmitters {
        /** Word for a block state (0 = not reported). Mesh build threads: pure and thread-safe. */
        int emitterWordFor(BlockState state);

        /** One section's emitters: {@code (long) word << 15 | (y << 10 | z << 5 | x)}. Mesh build threads; copy. */
        void sectionEmitters(int lodLevel, int sectionX, int sectionY, int sectionZ, long[] emitters, int count);

        /** Whether reports are wanted now (for example while the feature is active). Any thread. */
        boolean wanted();
    }

    /**
     * A feature mod's handler for NeoVoxy's LOD column tops (API 4, NeoVoxy 1.44.1+): per built LOD section, the highest
     * shadow-casting and water voxel of each of its 32x32 columns. Register with {@link #setLodColumns}.
     */
    public interface LodColumns {
        /** {@code top}/{@code water}: voxel y in the section (0-31) or -1, index {@code z << 5 | x}. Mesh threads; copy. */
        void sectionColumns(int lodLevel, int sectionX, int sectionY, int sectionZ, short[] top, short[] water);

        /** Whether reports are wanted now. Any thread. */
        boolean wanted();
    }

    /**
     * A feature mod's fog for NeoVoxy's LOD composite (API 4): GLSL statements inside
     * {@code void voxyExt_fog(inout vec3 colour, vec3 position, float dist, inout float builtIn)} reading
     * {@code voxyExt_fogData[8]}, and those 8 vec4 per frame. Register with {@link #setLodFog} during mod construction
     * (the composite shaders are built with it).
     */
    public interface LodFog {
        String glsl();

        /** 32 floats, zeroed before the call. Render thread. */
        void data(float[] out);
    }

    private static volatile LodEmitters lodEmitters;
    private static volatile LodColumns lodColumns;
    /** NeoVoxy's LOD extension API version (0 when there is none). */
    static volatile int apiVersion;

    public static void setLodEmitters(LodEmitters handler) {
        lodEmitters = handler;
    }

    /** NeoVoxy reports LOD emitters (API 3) and a handler wants them. */
    public static boolean lodEmittersAvailable() {
        return apiVersion >= 3 && backend instanceof NativeVoxyBackend;
    }

    public static void setLodColumns(LodColumns handler) {
        lodColumns = handler;
    }

    /** NeoVoxy reports LOD column tops (API 4). */
    public static boolean lodColumnsAvailable() {
        return apiVersion >= 4 && backend instanceof NativeVoxyBackend;
    }

    /** 0.12.0: also while the shared {@link com.solarbiscuit.atmosphera.lib.world.LodTerrain} field runs. */
    static boolean needsSectionColumns() {
        if (apiVersion < 4) {
            return false;
        }
        LodColumns handler = lodColumns;
        return handler != null && handler.wanted() || com.solarbiscuit.atmosphera.lib.world.LodTerrain.wanted();
    }

    static void sectionColumns(int lodLevel, int x, int y, int z, short[] top, short[] water) {
        com.solarbiscuit.atmosphera.lib.world.LodTerrain.offer(lodLevel, x, y, z, top, water);
        LodColumns handler = lodColumns;
        if (handler != null && handler.wanted()) { // 0.20.0: the reports may be there for the terrain field alone
            handler.sectionColumns(lodLevel, x, y, z, top, water);
        }
    }

    /**
     * 0.20.0: NeoVoxy stopped its renderer after the client left the world (API 7), so no section of it is reported any
     * more. {@code AtmosClient} clears the terrain field when the level is left, while mesh threads may still be
     * reporting; what came in between goes here. Render thread.
     */
    static void worldClosed() {
        com.solarbiscuit.atmosphera.lib.world.LodTerrain.clear();
    }

    /**
     * The 0.11 single LOD fog handler. 0.12.0: kept as the "legacy" provider of {@link LodFogChain} (vec4 0 and up of
     * {@code voxyExt_fogData}); new code registers a {@link LodFogChain.Provider}, which can share the composite with
     * others and own the LOD fog.
     */
    @Deprecated
    public static void setLodFog(LodFog handler) {
        LodFogChain.setLegacy(handler == null ? null : new LodFogChain.Legacy() {
            @Override
            public String glsl() {
                return handler.glsl();
            }

            @Override
            public void data(float[] out) {
                handler.data(out);
            }
        });
    }

    /** NeoVoxy's LOD composite runs extension fog (API 4). */
    public static boolean lodFogAvailable() {
        return apiVersion >= 4 && backend instanceof NativeVoxyBackend;
    }

    static String fogGlsl() {
        return apiVersion < 4 ? "" : LodFogChain.glsl();
    }

    static void fogData(float[] out) {
        LodFogChain.data(out);
    }

    static boolean needsSectionEmitters() {
        LodEmitters handler = lodEmitters;
        return handler != null && apiVersion >= 3 && handler.wanted();
    }

    static int emitterWordFor(BlockState state) {
        LodEmitters handler = lodEmitters;
        return handler == null ? 0 : handler.emitterWordFor(state);
    }

    static void sectionEmitters(int lodLevel, int x, int y, int z, long[] emitters, int count) {
        LodEmitters handler = lodEmitters;
        if (handler != null) {
            handler.sectionEmitters(lodLevel, x, y, z, emitters, count);
        }
    }

    /**
     * Runs right before every LOD draw on the render thread (bind textures the LOD snippets sample). 0.13.0: the same as
     * {@link com.solarbiscuit.atmosphera.lib.compat.lod.LodDraw#add}, which also runs before Distant Horizons' LOD draws.
     */
    public static void addBeforeLodDraw(Runnable action) {
        com.solarbiscuit.atmosphera.lib.compat.lod.LodDraw.add(action);
    }

    /**
     * 0.11.4: reasons asked since the last flush, joined into one rebuild. 0.13.11: a concurrent set, so a request made
     * off the render thread (config or resource reload) cannot break the flush with a ConcurrentModificationException.
     */
    private static final java.util.Set<String> PENDING_REBUILD = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Asks NeoVoxy to rebuild its LOD renderer (meshes included), for example to collect emitters again.
     * <p>
     * 0.11.4 (integration test IT-6, IT-7): the request is held until the next frame starts, so requests made in the
     * same frame become one rebuild (joining a world made two back to back), and it is dropped when there is no level
     * or the client is leaving it (rebuilds were asked of a renderer that was shutting down). Render thread.
     */
    public static void requestRendererRebuild(String reason) {
        if (backend instanceof NativeVoxyBackend) {
            PENDING_REBUILD.add(reason);
            rebuildRequestedNs = System.nanoTime();
        }
    }

    /** 0.17.4: section report reasons since the last flush (a full rebuild in the same flush covers them). */
    private static final java.util.Set<String> PENDING_REMESH = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 0.17.4: asks NeoVoxy to let every loaded LOD section report again (columns, emitters), for a feature that started
     * after they were built. 0.20.0: NeoVoxy 1.49.0 (API 7) only reports them; 1.47.2 (API 6) meshes them again in
     * place, which gave this its name; older NeoVoxy gets the full rebuild. Not for a change in the meshes. Held until the next frame like
     * {@link #requestRendererRebuild}, and counted as a rebuild request by {@link #nanosSinceRebuildRequest}.
     * Render thread.
     */
    public static void requestSectionRemesh(String reason) {
        if (backend instanceof NativeVoxyBackend) {
            PENDING_REMESH.add(reason);
            rebuildRequestedNs = System.nanoTime();
        }
    }

    private static volatile long rebuildRequestedNs = System.nanoTime() - 3_600_000_000_000L;

    /** 0.12.1: nanoseconds since anyone (the lib's LOD terrain field included) last asked for a renderer rebuild. */
    public static long nanosSinceRebuildRequest() {
        return System.nanoTime() - rebuildRequestedNs;
    }

    /** 0.11.4: sends the held rebuild requests as one (render tick start, from {@code AtmosClient}). */
    public static void flushRendererRebuild() {
        if (PENDING_REBUILD.isEmpty() && PENDING_REMESH.isEmpty()) {
            return;
        }
        net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
        String reason = drain(PENDING_REBUILD);
        String remeshReason = drain(PENDING_REMESH);
        if (level == null || com.solarbiscuit.atmosphera.lib.client.AtmosClient.leaving(level)
                || !(backend instanceof NativeVoxyBackend nativeBackend)) {
            return;
        }
        if (reason != null) {
            // 0.17.4: a full rebuild meshes every section too, so it answers the report requests of the same frame
            nativeBackend.requestRendererRebuild(remeshReason == null ? reason : reason + "; " + remeshReason);
        } else if (remeshReason != null) {
            nativeBackend.requestSectionReports(remeshReason);
        }
    }

    /** The reasons joined with "; ", removed from {@code pending}; null when there were none. */
    private static String drain(java.util.Set<String> pending) {
        java.util.List<String> reasons = new java.util.ArrayList<>();
        for (java.util.Iterator<String> it = pending.iterator(); it.hasNext(); ) {
            reasons.add(it.next());
            it.remove();
        }
        return reasons.isEmpty() ? null : String.join("; ", reasons);
    }

    /** Client setup, after the registries are frozen. Render thread. */
    public static void init() {
        Mode mode = LibConfig.voxyBackend.get();
        if (mode == Mode.OFF) {
            status = "off (voxy_backend = off)";
            return;
        }
        if (!AtmosCompat.isLoaded("voxy")) {
            status = "Voxy not installed";
            return;
        }
        boolean lodShading = VoxyHostGlsl.hasLodShading();
        if (!lodShading && !LodFogChain.hasProviders()) {
            status = "no Atmosphera feature has LOD shading or LOD fog";
            return;
        }
        Backend chosen = null;
        String failure = null;
        if (mode != Mode.TEXT_PATCH) {
            try {
                chosen = NativeVoxyBackend.tryRegister();
            } catch (Throwable t) {
                failure = "native: " + t;
            }
            if (chosen == null && failure == null) {
                failure = "native: NeoVoxy LOD shader extension API not found";
            }
        }
        if (chosen == null && mode != Mode.NATIVE && lodShading) {
            chosen = TextPatchVoxyBackend.tryEnable();
            if (chosen == null) {
                failure = (failure == null ? "" : failure + "; ") + "text patch: " + TextPatchVoxyBackend.problem();
            }
        }
        if (chosen == null) {
            status = "unavailable (" + failure + ")";
            AtmospheraLib.LOGGER.warn("Atmosphera LOD shading is off: {}", failure);
            return;
        }
        backend = chosen;
        status = chosen.name();
        signature = signature();
        FrameUniforms.setLodSource(VoxyBridge::writeLod);
        AtmosState.addListener((state, tier) -> {
            long now = signature();
            if (now != signature) {
                signature = now;
                Backend current = backend;
                if (current != null) current.requestShaderRebuild("Atmosphera LOD features changed");
            }
        });
        AtmospheraLib.LOGGER.info("Atmosphera LOD shading via {}", chosen.name());
    }

    public static String status() {
        return status;
    }

    /** From the Voxy ShaderLoader mixin: the patched source while the text-patch backend is in use, else the input. */
    public static String textPatch(String id, String source) {
        return backend instanceof TextPatchVoxyBackend ? TextPatchVoxyBackend.apply(id, source) : source;
    }

    public static boolean isActive() {
        return backend != null;
    }

    /** 0.12.0: how far NeoVoxy's LODs reach (blocks; API 5), 0 when unknown or Voxy is not in use. */
    public static float lodFarDistance() {
        Backend current = backend;
        return current == null ? 0f : current.farDistance();
    }

    /**
     * Active LOD features, one bit each: when it changes, the LOD shaders are recompiled with the new set. 0.13.0: also
     * the Distant Horizons terrain program's.
     */
    public static long signature() {
        long bits = 0;
        int i = 0;
        for (AtmosFeature feature : ShaderSnippets.featuresAt(ShaderHook.LOD_DECL, ShaderHook.LOD_VERTEX, ShaderHook.LOD_FRAGMENT)) {
            if (feature.isActive()) bits |= 1L << (i & 63);
            i++;
        }
        return bits;
    }

    /** Material word of a block state for Voxy's LOD models (bake thread). Static: independent of active features. */
    public static int materialBitsFor(BlockState state) {
        int bits = 0;
        int shape = 0;
        for (MeshHooks.BlockEntry entry : MeshHooks.blockHooks()) {
            try {
                bits |= entry.hook().lodMaterialBits(state);
                shape |= entry.hook().lodShape(state);
            } catch (RuntimeException | LinkageError e) {
                // A broken hook only loses its own bits
                com.solarbiscuit.atmosphera.lib.util.FaultLog.once(entry.hook().getClass().getName(), "its effect is missing on LOD blocks", e);
            }
        }
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            for (MeshHooks.FluidEntry entry : MeshHooks.fluidHooks()) {
                try {
                    bits |= entry.hook().lodMaterialBits(fluid);
                } catch (RuntimeException | LinkageError e) {
                    // as above
                    com.solarbiscuit.atmosphera.lib.util.FaultLog.once(entry.hook().getClass().getName(), "its effect is missing on LOD water", e);
                }
            }
        }
        int word = bits & 31;
        word |= (shape & (BlockMeshHook.LOD_ANCHOR_BOTTOM | BlockMeshHook.LOD_ANCHOR_TOP)) << WORD_ANCHOR_SHIFT;
        if ((shape & BlockMeshHook.LOD_UNMERGED) != 0) word |= WORD_UNMERGED;
        return word;
    }

    /** True when some active LOD fragment feature reads the scene depth (Torrente's water thickness). */
    static boolean needsOpaqueDepth() {
        return ShaderSnippets.any(f -> f.isActive() && f.uses(AtmosFeature.Uses.SCENE_DEPTH), ShaderHook.LOD_FRAGMENT);
    }

    /** Static (meshing): a waving-foliage feature has LOD vertex code, whether or not it is switched on right now. */
    static boolean needsUnmergedFoliage() {
        Set<AtmosFeature> features = ShaderSnippets.featuresAt(ShaderHook.LOD_VERTEX);
        for (AtmosFeature feature : features) {
            if (feature.capabilities().contains(Capability.WAVING_FOLIAGE)) return true;
        }
        return false;
    }

    static boolean animating() {
        return ShaderSnippets.any(AtmosFeature::isActive, ShaderHook.LOD_VERTEX, ShaderHook.LOD_FRAGMENT);
    }

    // ---- NeoVoxy API 5 (1.45.0) ----------------------------------------------------------------------------------

    /** 0.12.0: per-feature still-camera refresh rates set by their mods ({@link #setLodRefreshHz}). */
    private static final java.util.Map<AtmosFeature, Integer> REFRESH_HZ = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * How often a feature's LOD shading needs a new LOD image while the camera stands still, in frames a second (0 =
     * every frame). Without a call: 0 for {@link Capability#WAVING_FOLIAGE} (vertex sway), 30 for water shading and
     * waves, 15 for everything else (the sun's angle). NeoVoxy 1.45.0+ reuses a still image at most
     * 50 ms in any case. Any thread.
     */
    public static void setLodRefreshHz(AtmosFeature feature, int hz) {
        REFRESH_HZ.put(feature, Math.max(0, hz));
    }

    private static int refreshHzOf(AtmosFeature feature) {
        Integer set = REFRESH_HZ.get(feature);
        if (set != null) {
            return set;
        }
        if (feature.capabilities().contains(Capability.WAVING_FOLIAGE)) {
            return 0;
        }
        if (feature.capabilities().contains(Capability.WATER_SHADING) || feature.capabilities().contains(Capability.WATER_WAVES)) {
            return 30;
        }
        return 15;
    }

    /** API 5 {@code animationRefreshHz}: the highest rate any active LOD feature asks for (0 when one needs every frame). */
    static int animationRefreshHz() {
        int highest = 1;
        for (AtmosFeature feature : ShaderSnippets.featuresAt(ShaderHook.LOD_VERTEX, ShaderHook.LOD_FRAGMENT)) {
            if (!feature.isActive()) {
                continue;
            }
            int hz = refreshHzOf(feature);
            if (hz == 0) {
                return 0;
            }
            highest = Math.max(highest, hz);
        }
        return highest;
    }

    /** API 5 {@code REQUIRE_SHADES_WATER}: an active LOD fragment feature shades water (Torrente). */
    static boolean shadesWater() {
        return ShaderSnippets.any(f -> f.isActive() && f.capabilities().contains(Capability.WATER_SHADING),
                ShaderHook.LOD_FRAGMENT);
    }

    /** API 5: after each LOD terrain draw (GPU timers). Render thread. */
    static void afterLodDraw(boolean translucent) {
        GpuTimers.end(translucent ? "lod_translucent" : "lod_opaque");
    }

    /** The frame {@code lod_total} is open in, -1 when closed. */
    private static long lodTotalFrame = -1;

    /** 0.18.0: once a frame: every begin opened a CPU section of its own, and only the last one was closed. */
    private static void beginLodTotal() {
        long frame = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
        if (lodTotalFrame != frame) {
            lodTotalFrame = frame;
            GpuTimers.begin("lod_total");
        }
    }

    /** API 5: around NeoVoxy's composite (GPU timers; {@code lod_total} runs from the first LOD draw to here). */
    static void beforeComposite() {
        if (AtmosClient.stopped()) {
            return;
        }
        beginLodTotal();
        GpuTimers.begin("lod_composite");
    }

    static void afterComposite() {
        GpuTimers.end("lod_composite");
        GpuTimers.end("lod_total");
        lodTotalFrame = -1;
    }

    /** Before every LOD draw: the AtmosFrame buffer must be current and bound (Xenon may not have drawn this frame). */
    static void beforeLodDraw(boolean translucent) {
        if (AtmosClient.stopped()) {
            return; // 0.24.0: NeoVoxy draws on while the world is saved; the timers and the frame block are gone
        }
        if (apiVersion >= 5) { // API 4 has no matching "after" callbacks
            beginLodTotal();
            GpuTimers.begin(translucent ? "lod_translucent" : "lod_opaque");
        }
        com.solarbiscuit.atmosphera.lib.compat.lod.LodDraw.before();
    }

    private static void writeLod(float[] out) {
        Backend current = backend;
        if (current == null) return;
        out[0] = current.fadeStart();
        out[1] = current.fadeEnd();
        out[2] = current.vanillaDistance();
        out[3] = 1f;
    }

    /** For {@code /atmosphera status}. */
    public static List<String> describe() {
        if (backend instanceof NativeVoxyBackend && apiVersion >= 5) {
            return List.of("Voxy LOD shading: " + status + " | API " + apiVersion + " | refresh "
                    + (animationRefreshHz() == 0 ? "every frame" : animationRefreshHz() + " Hz")
                    + (shadesWater() ? " | shades water" : ""), LodFogChain.describe(), LodUnits.describe());
        }
        return List.of("Voxy LOD shading: " + status + (apiVersion > 0 ? " | API " + apiVersion : ""),
                LodFogChain.describe(), LodUnits.describe());
    }
}
