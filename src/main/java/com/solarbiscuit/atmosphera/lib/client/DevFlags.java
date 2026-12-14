package com.solarbiscuit.atmosphera.lib.client;

import com.solarbiscuit.atmosphera.lib.options.AtmosPaths;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Developer switches, read once at startup from system properties ({@code -Datmospheralib.debugFeatures=true},
 * {@code -Datmospheralib.statusEvery=N}) or from {@code config/Atmosphera/atmospheralib-dev.properties}
 * ({@code debug_features}, {@code status_every}, {@code clock_log}, {@code shot_file}, {@code hide_gui}, ...). The file exists for launchers that keep JVM arguments in memory.
 */
public final class DevFlags {
    public static final boolean DEBUG_FEATURES;
    public static final int STATUS_EVERY;
    /** Logs the world clock once a second: raw game time vs the smoothed AtmosClock. */
    public static final boolean CLOCK_LOG;
    /**
     * Test screenshots without keyboard focus: while set, a file {@code atmos_shot.request} in the game directory is
     * taken as a request (deleted, then a screenshot saved as with F2). For tools that cannot focus the window.
     */
    public static final boolean SHOT_FILE;
    /**
     * Test screenshots without the HUD ({@code hide_gui=true}, 0.6.2): the GUI is hidden (as with F1) on every tick in
     * a world, which also hides minimap overlays and the hand. For shots of the screen centre (sun, beams).
     */
    public static final boolean HIDE_GUI;
    /** Caps the texture units the lib may assign ({@code max_units}, 0 = the driver's), to test the fallback (0.4.0). */
    public static final int MAX_UNITS;
    /**
     * Test screenshots of animated effects ({@code clock_override=v1,v2,...}, seconds): atmos_Time.x and .y are held
     * at v1, then v2, ..., each for {@code clock_hold} seconds (default 20) from the first frame in a world, the last
     * value staying. Empty = the real clocks. For frame-exact A/Bs of water and the hourly-wrap check (0.4.0).
     */
    public static final float[] CLOCK_OVERRIDE;
    public static final float CLOCK_HOLD;
    /**
     * Test of the reload ({@code reload_at=S}, 0.8.0): S seconds into the first world, runs the full reload (settings
     * and shaders) as {@code /atmosphera reload shaders} would, and logs the summary. 0 = off.
     */
    public static final int RELOAD_AT;
    /**
     * Test of the settings screens ({@code settings_screen=S:kind:modid}, 0.10.0): S seconds into the first world,
     * opens Video Settings (kind {@code embeddium}; {@code reeses} for Xenon's Reese's-style screen, 0.10.1) or the
     * library's own screen ({@code vanilla}) at that mod's page.
     * Empty = off.
     */
    public static final String SETTINGS_SCREEN;
    /** Test of a group's title row ({@code settings_toggle=S:modid/page/group}, 0.10.1): toggles it S seconds in. */
    public static final String SETTINGS_TOGGLE;
    /**
     * Test of entity ripples ({@code ripple_log=true}, 0.11.6): Torrente logs, once a second, the ripples it sent per
     * entity type and kind (move, fall, rise, breach).
     */
    public static final boolean RIPPLE_LOG;
    /**
     * Test of motion artefacts ({@code camera_sweep=FROM:TO:DEG_PER_S}, 0.14.1): from FROM to TO seconds after joining,
     * the rendered camera yaw sweeps back and forth 35 degrees either side at DEG_PER_S, changed every frame (a
     * command teleport turns once per tick, so temporal passes settle between turns and hide what mouse look shows).
     * Null when unset.
     */
    public static final float[] CAMERA_SWEEP;
    /**
     * Test of the LOD cloud shade ({@code lod_cloud_debug=1|2}, 0.13.4): LOD fragments that run the plain cloud shade
     * show its inputs instead. 1: red cloud transmittance, green direct-sun share (sky squared times facing), blue 1
     * while no map is published; 2: red sky light, green facing, blue geometric normal y (0.5 = level). 0 = off.
     */
    public static final int LOD_CLOUD_DEBUG;
    /**
     * Test of the profiles ({@code profile_test=S:action:name,...}, 0.15.0): S seconds into the first world, {@code preset}
     * (low, medium, high for every mod), {@code save} or {@code load} (a custom profile), as the screens do. Empty = off.
     */
    public static final String PROFILE_TEST;

    private static final Properties FILE = new Properties();

    /** 0.15.0: any other property of the dev file, for A/B tests inside one mod; {@code def} when it is not set. */
    public static String text(String key, String def) {
        return FILE.getProperty(key, def).trim();
    }

    static {
        Properties file = FILE;
        Path path = AtmosPaths.file("atmospheralib-dev.properties");
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path)) {
                file.load(reader);
            } catch (IOException ignored) {
                // No dev flags.
            }
        }
        int cloudDebug;
        try {
            cloudDebug = Integer.parseInt(file.getProperty("lod_cloud_debug", "0").trim());
        } catch (NumberFormatException e) {
            cloudDebug = 0;
        }
        LOD_CLOUD_DEBUG = cloudDebug;
        PROFILE_TEST = file.getProperty("profile_test", "").trim();
        DEBUG_FEATURES = Boolean.getBoolean("atmospheralib.debugFeatures")
                || Boolean.parseBoolean(file.getProperty("debug_features", "false").trim());
        int every = Integer.getInteger("atmospheralib.statusEvery", 0);
        if (every == 0) {
            try {
                every = Integer.parseInt(file.getProperty("status_every", "0").trim());
            } catch (NumberFormatException e) {
                every = 0;
            }
        }
        STATUS_EVERY = every;
        CLOCK_LOG = Boolean.parseBoolean(file.getProperty("clock_log", "false").trim());
        SHOT_FILE = Boolean.parseBoolean(file.getProperty("shot_file", "false").trim());
        HIDE_GUI = Boolean.parseBoolean(file.getProperty("hide_gui", "false").trim());
        int units;
        try {
            units = Integer.parseInt(file.getProperty("max_units", "0").trim());
        } catch (NumberFormatException e) {
            units = 0;
        }
        MAX_UNITS = units;
        String clocks = file.getProperty("clock_override", "").trim();
        float[] values = new float[0];
        if (!clocks.isEmpty()) {
            try {
                String[] parts = clocks.split(",");
                values = new float[parts.length];
                for (int i = 0; i < parts.length; i++) {
                    values[i] = Float.parseFloat(parts[i].trim());
                }
            } catch (NumberFormatException e) {
                values = new float[0];
            }
        }
        CLOCK_OVERRIDE = values;
        float hold;
        try {
            hold = Float.parseFloat(file.getProperty("clock_hold", "20").trim());
        } catch (NumberFormatException e) {
            hold = 20f;
        }
        CLOCK_HOLD = Math.max(1f, hold);
        int reloadAt;
        try {
            reloadAt = Integer.parseInt(file.getProperty("reload_at", "0").trim());
        } catch (NumberFormatException e) {
            reloadAt = 0;
        }
        RELOAD_AT = reloadAt;
        SETTINGS_SCREEN = file.getProperty("settings_screen", "").trim();
        SETTINGS_TOGGLE = file.getProperty("settings_toggle", "").trim();
        RIPPLE_LOG = Boolean.parseBoolean(file.getProperty("ripple_log", "false").trim());
        float[] sweep = null;
        String[] sweepParts = file.getProperty("camera_sweep", "").trim().split(":");
        if (sweepParts.length == 3) {
            try {
                sweep = new float[] {Float.parseFloat(sweepParts[0]), Float.parseFloat(sweepParts[1]),
                        Float.parseFloat(sweepParts[2])};
            } catch (NumberFormatException e) {
                sweep = null;
            }
        }
        CAMERA_SWEEP = sweep;
    }

    private DevFlags() {
    }
}
