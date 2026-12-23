package com.solarbiscuit.atmosphera.lib.world;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;

/**
 * The drawn sky's colours (0.7.2). A sky mod (Atmosphera 0.3 "Firmament") registers a {@link Provider}; while its feature
 * is active, the frame block's {@code atmos_SkyColor} is the provider's sky colour above the camera instead of
 * vanilla's {@code ClientLevel.getSkyColor}, so water reflections (Torrente) and light (Lumis) follow the sky that is
 * actually on screen. The fog colour stays the game's (biome fog, Atmospherics).
 */
public final class SkySource {
    /** What a sky mod reports, once per frame or more, on the render thread. Keep it cheap. */
    public interface Provider {
        /** The sky's colour high above the camera, linear 0..1 like vanilla's sky colour; false when not drawn now. */
        boolean skyColor(float[] rgb);

        /**
         * The moon's colour as a multiplier on its usual light (0.8.3), for events that change it: a lunar eclipse
         * gives a dim copper red. Return false while the moon is its usual colour.
         */
        default boolean moonTint(float[] rgb) {
            return false;
        }

        /**
         * Light a sky event adds to the night (0.9.2), such as a bright nebula: rgb its colour (linear) times how
         * strongly it shows now, each about 0..1. Return false while there is none. The moon is not taken into account:
         * a light mod weighs it against the moonlight itself.
         */
        default boolean nightLight(float[] rgb) {
            return false;
        }

        /**
         * The colour of direct sunlight at a height (0.10.1): the sun's light after its path through the sky mod's
         * atmosphere to {@code altitude} (blocks, world y), linear, 1 = full noon sun. Reddens and dims towards sunset
         * and goes to 0 once the Earth's shadow covers that height. False when the sky mod does not model it.
         */
        default boolean sunColor(float altitude, float[] rgb) {
            return false;
        }

        /**
         * Light a daytime sky event adds (0.10.2), such as a bright halo or sun dogs: rgb its colour (linear) times how
         * strongly it shows now, each about 0..1. Return false while there is none. A light mod adds a small share of
         * it to the daylight.
         */
        default boolean dayLight(float[] rgb) {
            return false;
        }

        /** The drawn sun's angular radius in radians (0.15.0), for its mirror image on water; 0 = not reported. */
        default float sunRadius() {
            return 0f;
        }
    }

    /** 0.15.0: the sun's radius a sky mod draws when it does not report one (0.75 degrees, Atmosphera's at 100%). */
    private static final float SKY_MOD_SUN = (float) Math.toRadians(0.75);
    /** 0.15.0: vanilla's sun: the 8-texel core of sun.png on a quad 60 wide at distance 100. */
    private static final float VANILLA_SUN = (float) Math.atan(0.075);

    /** The drawn sun's angular radius in radians (0.15.0). Render thread. */
    public static float sunRadius() {
        Provider p = active() ? provider : null;
        if (p == null) {
            return VANILLA_SUN;
        }
        float r = p.sunRadius();
        return r > 0f && r < 1f ? r : SKY_MOD_SUN; // 0.18.0 (WMS-008): radians; no sun fills half the sky
    }

    /**
     * 0.17.8: the family's "golden sun" (Lumis's {@code sun.golden_sun}): true draws the sun of
     * docs/Research/Lumis/OH-SHINY-SUN-STUDY.md (gold limb, gold glow and reflection), false the earlier white sun. One
     * switch for every mod that draws a part of the sun, so the disc, its glow and its reflection agree. True while no
     * mod sets it (Lumis not installed). Shaders read it as {@code atmos_SunDisc.y}.
     */
    private static volatile boolean goldenSun = true;

    /** 0.17.8: whether the sun is drawn golden (see {@link #setGoldenSun}). Any thread. */
    public static boolean goldenSun() {
        return goldenSun;
    }

    /** 0.17.8: set by the mod that owns the option (Lumis), each frame or on change. Any thread. */
    public static void setGoldenSun(boolean golden) {
        goldenSun = golden;
    }

    private static volatile Provider provider;
    private static volatile AtmosFeature owner;
    private static final float[] RGB = new float[3];
    private static final float[] TINT = new float[3];
    private static final float[] NIGHT = new float[3];
    private static final float[] SUN = new float[3];
    private static final float[] DAY = new float[3];

    private SkySource() {
    }

    /** 0.18.0 (WMS-008): one color that is not a number spread from the frame block to every shader that reads it. */
    private static boolean finite(float[] rgb) {
        return Float.isFinite(rgb[0]) && Float.isFinite(rgb[1]) && Float.isFinite(rgb[2]);
    }

    /** Registers the sky provider, active while {@code feature} is active. One provider; the last one wins. */
    public static synchronized void register(AtmosFeature feature, Provider candidate) {
        owner = java.util.Objects.requireNonNull(feature, "feature");
        provider = java.util.Objects.requireNonNull(candidate, "provider");
    }

    /** True while a provider's feature is active. Any thread. */
    public static boolean active() {
        AtmosFeature feature = owner;
        return provider != null && feature != null && feature.isActive();
    }

    /** Fills out[0..2] with the drawn sky's colour and returns true, or returns false (use vanilla's). Render thread. */
    public static boolean skyColor(float[] out) {
        Provider p = active() ? provider : null;
        if (p == null || !p.skyColor(RGB) || !finite(RGB)) {
            return false;
        }
        out[0] = RGB[0];
        out[1] = RGB[1];
        out[2] = RGB[2];
        return true;
    }

    /**
     * Fills out[0..2] with the moon's tint (0.8.3) and returns true while a sky event changes it; otherwise leaves
     * {@code out} alone and returns false (the moon is its usual colour). For night light (Lumis). Render thread.
     */
    public static boolean moonTint(float[] out) {
        Provider p = active() ? provider : null;
        if (p == null || !p.moonTint(TINT) || !finite(TINT)) {
            return false;
        }
        out[0] = TINT[0];
        out[1] = TINT[1];
        out[2] = TINT[2];
        return true;
    }

    /**
     * Fills out[0..2] with the light a sky event adds to the night (0.9.2, see {@link Provider#nightLight}) and returns
     * true; otherwise leaves {@code out} alone and returns false. For night light (Lumis). Render thread.
     */
    public static boolean nightLight(float[] out) {
        Provider p = active() ? provider : null;
        if (p == null || !p.nightLight(NIGHT) || !finite(NIGHT)) {
            return false;
        }
        out[0] = NIGHT[0];
        out[1] = NIGHT[1];
        out[2] = NIGHT[2];
        return true;
    }

    /**
     * Fills out[0..2] with the colour of sunlight at {@code altitude} (0.10.1, see {@link Provider#sunColor}) and
     * returns true; otherwise leaves {@code out} alone and returns false (no sky mod, or it does not model it). Shared
     * by the sky and light (Lumis) so both have one sunset colour. Render thread.
     */
    public static boolean sunColor(float altitude, float[] out) {
        Provider p = active() ? provider : null;
        if (p == null || !p.sunColor(altitude, SUN) || !finite(SUN)) {
            return false;
        }
        out[0] = SUN[0];
        out[1] = SUN[1];
        out[2] = SUN[2];
        return true;
    }

    /**
     * Fills out[0..2] with the light a daytime sky event adds (0.10.2, see {@link Provider#dayLight}) and returns true;
     * otherwise leaves {@code out} alone and returns false. For daylight (Lumis). Render thread.
     */
    public static boolean dayLight(float[] out) {
        Provider p = active() ? provider : null;
        if (p == null || !p.dayLight(DAY) || !finite(DAY)) {
            return false;
        }
        out[0] = DAY[0];
        out[1] = DAY[1];
        out[2] = DAY[2];
        return true;
    }
}
