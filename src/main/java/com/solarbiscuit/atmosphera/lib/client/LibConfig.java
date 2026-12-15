package com.solarbiscuit.atmosphera.lib.client;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.options.ChangeTier;

/** AtmospheraLib's own settings ({@code config/Atmosphera/atmospheralib-client.toml}). */
public final class LibConfig {
    /** Developer features that exercise the whole API; only declared when {@link DevFlags#DEBUG_FEATURES} is set. */
    public static final boolean DEBUG_FEATURES = DevFlags.DEBUG_FEATURES;

    public static AtmosOption<Boolean> gpuTimers;
    public static AtmosOption<Boolean> perfCounters;
    public static AtmosOption<Boolean> dumpShaders;
    /** 0.17.3 (LB-9): 3.30 programs compiled at GLSL 4.60 on a GL 4.6 context. */
    public static AtmosOption<Boolean> glsl460;
    public static AtmosOption<Boolean> debugLine;
    public static AtmosOption<com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge.Mode> voxyBackend;
    /** 0.12.0: Distant Horizons support (AUTO/OFF, restart). */
    public static AtmosOption<com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge.Mode> dhSupport;
    /** 0.12.0: the LOD surface pass over DH's colour. 0.13.0: unused by the family (the DH terrain program replaces it). */
    public static AtmosOption<Boolean> dhSurfacePass;
    /** 0.13.0: the family's LOD shading inside Distant Horizons' terrain program (compat.dh.DhTerrainProgram). */
    public static AtmosOption<Boolean> dhTerrainProgram;
    public static AtmosConfig.FeatureSwitch debugLeaf;
    public static AtmosConfig.FeatureSwitch debugWater;
    public static AtmosConfig.FeatureSwitch debugLight;

    private LibConfig() {
    }

    static void init() {
        // 0.10.0: was "Atmosphera", the sky mod's name. 0.15.0: the family's start page.
        AtmosConfig config = AtmosConfig.create(AtmospheraLib.MOD_ID, "Atmosphera Home");
        com.solarbiscuit.atmosphera.lib.options.HomeOptions.declare(config);
        config.section("general", "AtmospheraLib: shared settings for the Atmosphera mods (Gale, Torrente, Lumis).");
        gpuTimers = config.toggle("gpu_timers", false, ChangeTier.LIVE, "GPU timers",
                "Measure the GPU time of Atmosphera's passes and write it to logs/atmospheralib-gpu.csv every 10 s.");
        perfCounters = config.toggle("perf_counters", false, ChangeTier.LIVE, "Performance counters",
                "Measure the CPU time, draw calls, GL state calls and fragment-shader work of Atmosphera's passes (and "
                        + "the whole frame), and each mod's binds, uploads, off-heap and video memory. Written to "
                        + "logs/atmospheralib-cpu.csv, -gl.csv and -memory.csv every 10 s. For benchmarks; costs a little "
                        + "CPU while on.");
        debugLine = config.toggle("debug_line", false, ChangeTier.LIVE, "F3 status line",
                "Show how many Atmosphera features run, and the shaderpack state, on the F3 screen.");
        dumpShaders = config.toggle("dump_shaders", false, ChangeTier.RECOMPILE, "Dump patched shaders",
                "Write the patched terrain shaders to logs/atmospheralib-shaders/ when they are compiled (for debugging).");
        glsl460 = config.toggle("glsl_460", true, ChangeTier.RECOMPILE, "GLSL 4.60",
                "With OpenGL 4.6, the Atmosphera mods' terrain and screen shaders are compiled as GLSL 4.60 (newer "
                        + "functions for later features; no change in look or speed). Off: GLSL 3.30, as before 0.17.3. "
                        + "A screen shader that fails at 4.60 falls back to 3.30 by itself. Screen shaders follow after a "
                        + "restart or /atmosphera reload shaders.");
        voxyBackend = config.choice("voxy_backend", com.solarbiscuit.atmosphera.lib.compat.voxy.VoxyBridge.Mode.AUTO, ChangeTier.LIVE,
                "Voxy LOD shading",
                "How Torrente water and Gale sway reach Voxy's distant LOD terrain, so it matches the terrain nearby. "
                        + "AUTO: NeoVoxy's extension API, else patching Voxy's LOD shaders directly. NATIVE / TEXT_PATCH: only that one. "
                        + "OFF: LODs keep Voxy's own look. Restart the game to apply.");
        dhSupport = config.choice("dh_support", com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge.Mode.AUTO, ChangeTier.LIVE,
                "Distant Horizons support",
                "AUTO: when Distant Horizons is installed, haze and shafts stop at its LOD terrain, "
                        + "the Atmosphera mods shade it, and a mod that owns the LOD fog replaces DH's fog. "
                        + "OFF: DH is left alone. Restart the game to apply.");
        dhTerrainProgram = config.toggle("dh_terrain_program", true, ChangeTier.LIVE, "Shading on Distant Horizons LODs",
                "The Atmosphera mods' LOD shading (Lumis sunlight and shadows, Torrente water, Gale canopy; "
                        + "each keeps its own switch) runs inside Distant Horizons' terrain shader, as on "
                        + "NeoVoxy. Off: DH's LODs keep DH's own look. Never with a shaderpack.");
        dhSurfacePass = config.toggle("dh_surface_pass", true, ChangeTier.LIVE, "Distant Horizons surface pass",
                "Older way to shade Distant Horizons' LOD terrain: one pass over DH's colour before DH draws it, for "
                        + "add-ons that register LOD surface snippets. The Atmosphera mods use the DH terrain shader "
                        + "instead (dh_terrain_program). Runs only without a shaderpack.");
        if (DEBUG_FEATURES) {
            config.section("debug", "Developer test features (only present with debug_features=true in atmospheralib-dev.properties or -Datmospheralib.debugFeatures=true).");
            debugLeaf = config.featureSwitch("leaf_wave", false, "Debug: leaf wave + tint",
                    "Marks leaves with a material bit, sways them with the wind uniform and tints them magenta.");
            debugWater = config.featureSwitch("water_depth", false, "Debug: water depth ramp",
                    "Marks water with a material bit and colours it from cyan (thin) to navy (thick) using the scene depth copy.");
            debugLight = config.featureSwitch("light_bits", false, "Debug: light bits",
                    "Marks light-emitting blocks with light bits: orange on the top half, red on the bottom half (per-vertex bits).");
        }
        config.register();
    }
}
