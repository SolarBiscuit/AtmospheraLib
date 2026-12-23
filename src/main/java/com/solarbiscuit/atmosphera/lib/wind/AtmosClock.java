package com.solarbiscuit.atmosphera.lib.wind;

import net.minecraft.world.level.Level;

/**
 * World clock for everything that follows world time (waving, waves, wind gusts, weather cells). Common code since
 * 0.9.0: it loads on a dedicated server too.
 * <p>
 * On the client the clock of the level being drawn is smoothed ({@link ClientClock}, once per frame): raw
 * {@code level.getGameTime()} is overwritten by the server's time packets and can race for seconds after a server
 * hitch. Any other level, and every level on a server, reads raw game time: {@code gameTime / 20}. The two differ by
 * the smoothing's lag, usually well under a tick.
 * <p>
 * {@link #worldSeconds} is a volatile read, safe from any thread.
 */
public final class AtmosClock {
    /** 0.18.0 (CORE-008): the level and its time in one object: two fields could be read as a new world's time for the old one. */
    private record Now(Level level, double seconds) {
    }

    private static final Now NONE = new Now(null, 0.0);
    private static volatile Now now = NONE;
    // Render thread only (written by ClientClock).
    static double delta;
    static double override = Double.NaN;

    private AtmosClock() {
    }

    /** The smoothed time of the client's level. Render thread. */
    static void publish(Level level, double seconds) {
        now = new Now(level, seconds);
    }

    /** No client level: every level reads its raw game time. */
    static void clear() {
        now = NONE;
    }

    static Level tracked() {
        return now.level;
    }

    static double seconds() {
        return now.seconds;
    }

    /** The held clock value while the dev clock override is on (NaN otherwise). Render thread. */
    public static double overrideSeconds() {
        return override;
    }

    /** Smoothed world seconds of the client's level; raw game time for any other level and on a server. Any thread. */
    public static double worldSeconds(Level level, float partialTick) {
        Now n = now;
        return level == n.level && level != null ? n.seconds : (level.getGameTime() + (double) partialTick) / 20.0;
    }

    /** World seconds the client's clock advanced this frame (0 while paused, and always 0 on a server). Render thread. */
    public static double deltaSeconds() {
        return delta;
    }
}
