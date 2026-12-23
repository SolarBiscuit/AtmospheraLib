package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraftforge.fml.loading.FMLPaths;

/**
 * 0.17.3 (LB-9): the one place that decides the GLSL version of the family's 3.30 programs.
 * <p>
 * With an OpenGL 4.6 context and {@code general.glsl_460} on (the default), Xenon's terrain program and every post pass
 * written for {@code #version 330 core} compile at {@code #version 460 core}, with {@code ATMOS_GLSL_460} defined so a
 * snippet can use what only 4.60 has (and keep a 3.30 branch). Programs that already ask for 4.30 or 4.60, and the LOD
 * hosts' own programs (NeoVoxy, Distant Horizons), keep their version. The version alone changes no picture and no speed.
 * <p>
 * Fallbacks, for any driver: a post pass that fails at 4.60 is compiled again at 3.30, with one WARN naming it
 * ({@link GlslPrograms#compile}). Terrain is compiled by Xenon, where a failed compile ends the game, so it has a guard:
 * a marker file is written before the first 4.60 terrain compile and removed after 120 frames of terrain. A start that
 * ended in between leaves the marker, and from then on terrain stays at 3.30 (one WARN per start) until the file
 * {@code config/Atmosphera/atmospheralib-glsl460-failed} is deleted.
 */
public final class GlslVersion {
    public static final String V330 = "#version 330 core";
    public static final String V460 = "#version 460 core";
    /** The 4.60 line and the define, replacing {@link #V330}. */
    public static final String V460_LINE = V460 + "\n#define ATMOS_GLSL_460";

    private static final int TERRAIN_FRAMES = 120;
    private static volatile Boolean terrainAllowed;
    private static volatile boolean terrainPending;
    private static int terrainFrames;

    private GlslVersion() {
    }

    /** True when 3.30 programs compile at 4.60: a GL 4.6 context and the option on. */
    public static boolean use460() {
        if (GlCaps.version() < 46) {
            return false;
        }
        try {
            return com.solarbiscuit.atmosphera.lib.client.LibConfig.glsl460 == null
                    || com.solarbiscuit.atmosphera.lib.client.LibConfig.glsl460.get();
        } catch (IllegalStateException configNotLoaded) {
            return true;
        }
    }

    /** For Xenon's terrain program: {@link #use460()} and no failed 4.60 terrain start. Arms the guard. */
    public static synchronized boolean terrain460() {
        if (!use460()) {
            return false;
        }
        if (terrainAllowed == null) {
            Path failed = dir().resolve("atmospheralib-glsl460-failed");
            Path pending = dir().resolve("atmospheralib-glsl460-pending");
            try {
                Files.createDirectories(dir()); // 0.18.0 (GPU-019): on a fresh install the guard could not be written
                if (Files.exists(pending)) {
                    Files.move(pending, failed, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                terrainAllowed = !Files.exists(failed);
                if (terrainAllowed) {
                    Files.writeString(pending, "Written before Xenon compiles terrain at GLSL 4.60; removed after "
                            + TERRAIN_FRAMES + " frames of terrain. If the game stops in between, terrain stays at 3.30.\n");
                    terrainPending = true;
                } else {
                    AtmospheraLib.LOGGER.warn("A start ended while terrain was compiled at GLSL 4.60: terrain stays at "
                            + "3.30 (delete {} to try 4.60 again).", failed);
                }
            } catch (IOException | RuntimeException e) {
                terrainAllowed = true; // the guard cannot be kept here; do not take 4.60 away for that
            }
        }
        return terrainAllowed;
    }

    /** Each frame with terrain ({@link FrameUniforms#update}): removes the guard once terrain has run at 4.60. */
    static void terrainFrame() {
        if (!terrainPending || ++terrainFrames < TERRAIN_FRAMES) {
            return;
        }
        disarm();
    }

    /**
     * Takes the guard away: terrain ran at 4.60, or (0.18.0) the game is closing as it should. Quitting within the first
     * 120 frames left the marker, and the next start took 4.60 away for good.
     */
    public static void disarm() {
        synchronized (GlslVersion.class) {
            if (!terrainPending) {
                return;
            }
            terrainPending = false;
            try {
                Files.deleteIfExists(dir().resolve("atmospheralib-glsl460-pending"));
            } catch (IOException | RuntimeException e) {
                AtmospheraLib.LOGGER.debug("GLSL 4.60 guard not removed: {}", e.toString());
            }
        }
    }

    /** The source with its {@code #version 330 core} line raised to 4.60 (and the define), or as it was. */
    public static String raise(String source) {
        if (source == null) {
            return null;
        }
        int at = source.indexOf(V330);
        return at < 0 || !source.substring(0, at).isBlank() ? source
                : source.substring(0, at) + V460_LINE + source.substring(at + V330.length());
    }

    /** "4.60", "3.30 (option off)", ... for the status command. */
    public static String describe() {
        if (GlCaps.version() < 46) {
            return "3.30 (OpenGL " + GlCaps.describe() + ")";
        }
        if (!use460()) {
            return "3.30 (option off)";
        }
        return Boolean.FALSE.equals(terrainAllowed) ? "4.60, terrain 3.30 (a 4.60 start failed)" : "4.60";
    }

    private static Path dir() {
        return FMLPaths.CONFIGDIR.get().resolve("Atmosphera");
    }
}
