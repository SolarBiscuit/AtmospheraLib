package com.solarbiscuit.atmosphera.lib.world;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;

/**
 * The clouds as other mods see them (0.23.6; a first form lived from 0.7.0 to 0.16.1). A cloud mod (Atmosphera) registers a
 * {@link Provider}; Lumis reads how much of the sun they hide and where their shadows lie, without depending on that mod. Without
 * one, or while its feature is off, everything reads "clear sky".
 * <p>
 * Frame slots, for {@link CloudShadowShader}: {@code atmos_CloudShadow} (xy the camera's place in the map, z 1 / the map's size in blocks, w the
 * shadows' strength, 0 = none) and {@code atmos_CloudShadow2} (x the clouds' base over the camera, yz blocks the light moves sideways for each
 * block of height, w 1 / the clouds' depth).
 */
public final class CloudCover {
    /** What a cloud mod reports. On the render thread, several times a frame: hand out values worked out before. */
    public interface Provider {
        /** 0..1: how much of the sun by day, the moon by night, the clouds hide from the camera. Smooth over time. */
        float cover();

        /** 0..1: the share of its light that reaches the camera's place through the clouds, at the strength the player chose. */
        float light();

        /**
         * The shadow map: over each place on the clouds' base the share of light left there, in red. It repeats. 0 while
         * there is none this frame. Its id may change every frame.
         */
        int shadowTexture();

        /** Fills both frame slots as the class says; false while there are no shadows. */
        boolean shadow(float[] place, float[] ray);
    }

    private static volatile Provider provider;
    private static volatile AtmosFeature owner;
    private static final float[] PLACE = new float[4];
    private static final float[] RAY = new float[4];

    private CloudCover() {
    }

    /** Registers the cloud mod, active while {@code feature} is. One provider; the last one wins. */
    public static synchronized void register(AtmosFeature feature, Provider candidate) {
        owner = java.util.Objects.requireNonNull(feature, "feature");
        provider = java.util.Objects.requireNonNull(candidate, "provider");
    }

    private static Provider active() {
        AtmosFeature feature = owner;
        return feature != null && feature.isActive() ? provider : null;
    }

    /** How much of the sun by day, the moon by night, is behind clouds: 0 clear (also without a cloud mod) .. 1 hidden. */
    public static float cover() {
        Provider p = active();
        return p == null ? 0f : clamp(p.cover());
    }

    /** The share of sunlight that reaches the camera's place through the clouds: 1 without any. */
    public static float light() {
        Provider p = active();
        return p == null ? 1f : clamp(p.light());
    }

    /** The shadow map, or 0. Render thread. */
    public static int shadowTexture() {
        Provider p = active();
        return p == null ? 0 : p.shadowTexture();
    }

    /** {@code atmos_CloudShadow}. Written before {@link #writeRay}. */
    public static void writePlace(float[] out) {
        Provider p = active();
        java.util.Arrays.fill(RAY, 0f);
        if (p == null || p.shadowTexture() == 0 || !p.shadow(PLACE, RAY)) {
            return; // the slot is zero: no shadows
        }
        System.arraycopy(PLACE, 0, out, 0, 4);
    }

    /** {@code atmos_CloudShadow2}. */
    public static void writeRay(float[] out) {
        System.arraycopy(RAY, 0, out, 0, 4);
    }

    /** For the status line. */
    public static String describe() {
        Provider p = active();
        return p == null ? "none" : String.format(java.util.Locale.ROOT, "sun %.0f%% hidden, shadows %s", 100f * cover(),
                p.shadowTexture() == 0 ? "off" : "on");
    }

    private static float clamp(float v) {
        return v > 0f ? Math.min(1f, v) : 0f; // NaN counts as 0
    }
}
