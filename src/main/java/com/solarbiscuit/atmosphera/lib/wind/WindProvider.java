package com.solarbiscuit.atmosphera.lib.wind;

import net.minecraft.world.level.Level;

/**
 * Source of wind for every Atmosphera mod (Gale waving, Torrente waves, particles).
 * <p>
 * Must be a pure function of synced state (game time, weather, position, dimension) so every client in multiplayer
 * sees the same wind without any networking, and so it is safe to call from any thread (chunk builders, Particle
 * Core's parallel particle ticking). Never allocate per call.
 */
public interface WindProvider {
    String name();

    /** Wind for the whole frame (goes into the {@code atmos_Wind} uniform). */
    void global(Level level, float partialTick, WindVector out);

    /**
     * 0.11.9: the global wind at a given world-clock time ({@code AtmosClock.worldSeconds} units), for a simulation
     * that steps at its own times (Stratos's cloud field did until 0.5.6; nothing in the family asks now). Weather terms use the level's current
     * weather: only the clock terms follow {@code seconds}. The default ignores the time and returns the current
     * wind; a provider whose wind is a function of the clock overrides it.
     */
    default void globalAt(Level level, double seconds, WindVector out) {
        global(level, 1f, out);
    }

    /** Wind at a position; may add local variation on top of {@link #global}. */
    void sample(Level level, double x, double y, double z, float partialTick, WindVector out);
}
