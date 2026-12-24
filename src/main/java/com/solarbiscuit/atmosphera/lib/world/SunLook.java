package com.solarbiscuit.atmosphera.lib.world;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;

/**
 * 0.22.0: how the family draws the sun, worked out once per frame and read by everything that shows a part of it: the
 * sky mod's disc (Atmosphera), the pass over a sky of vanilla or a skybox and the lens (Lumis), and the sun's image on
 * water (Torrente). The light itself is {@code atmos_sunLight} in {@link com.solarbiscuit.atmosphera.lib.shader.ShaderLibrary}:
 * a disc far brighter than white, squeezed into the picture by a curve, so it is white to its edge and only the light
 * round it, or a low sun, shows its color. (Until 0.21.0 every mod had its own display colors, capped at white.)
 * <p>
 * The options are Lumis's; without it the defaults here hold. Render thread, except the getters of the style.
 */
public final class SunLook {
    /** The option {@code sun.style}. */
    public enum Style {
        /** White-hot, its color from the air it shines through. */
        RADIANT("Radiant"),
        /** The same with gold light round it at any hour. */
        GOLDEN("Golden"),
        /** The resource pack's sun.png (or the skybox's own sun), bright, with the light round it. */
        TEXTURED("Resource pack"),
        /** The sun of the versions before: a flat white disc. */
        CLASSIC("Classic");

        private final String title;

        Style(String title) {
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    /** Light of the disc against white, high in the sky. Its curve is 1 - exp(-light). */
    static final float CORE = 30f;
    /** The angle (radians) past the disc's edge where its light ends; the same number stands in the shader. */
    private static final float END = 0.24f;

    private static volatile Style style = Style.RADIANT;
    private static float brightness = 1f;
    private static float glare = 1f;
    private static boolean adapt;

    private static final float[] TINT = {1f, 1f, 1f};
    private static final float[] MODEL = new float[3];
    private static float air = 1f;
    private static float low;
    private static float gaze = 1f;
    private static long gazeNanos;

    private SunLook() {
    }

    /** Set by the mod that owns the options, every frame. */
    public static void options(Style newStyle, double newBrightness, double newGlare, boolean newAdapt) {
        style = java.util.Objects.requireNonNull(newStyle);
        brightness = finite((float) newBrightness, 0f, 3f);
        glare = finite((float) newGlare, 0f, 3f);
        adapt = newAdapt;
    }

    private static float finite(float v, float min, float max) {
        return Float.isFinite(v) ? Mth.clamp(v, min, max) : 1f;
    }

    /** Any thread. */
    public static Style style() {
        return style;
    }

    /**
     * Works out this frame's sun from {@link SunSource} and the sky mod's air ({@link SkySource#sunColor}).
     *
     * @param cameraY the camera's height in blocks
     */
    public static void update(float cameraY) {
        float sunY = SunSource.dirY();
        if (SkySource.sunColor(cameraY, MODEL)) {
            fromAir(MODEL, TINT);
            air = Mth.clamp(Math.max(MODEL[0], Math.max(MODEL[1], MODEL[2])), 0f, 1f);
        } else {
            air = byHeight(sunY, TINT);
        }
        low = 1f - smoothstep(0f, 0.30f, sunY);
        if (style == Style.GOLDEN) {
            TINT[1] *= 0.80f;
            TINT[2] *= 0.42f;
        }
        gaze(sunY);
    }

    /** The light's color after the air, its largest channel 1. Softer than the air's own, or a low sun would be a red coal. */
    static void fromAir(float[] light, float[] tint) {
        float peak = Math.max(light[0], Math.max(light[1], light[2]));
        for (int i = 0; i < 3; i++) {
            tint[i] = peak > 1e-5f ? (float) Math.pow(Math.max(light[i], 0f) / peak, 0.7) : i == 0 ? 1f : 0.4f;
        }
    }

    private static final float[][] RAMP = {
            // the sun's height (sine), then its color: peach on the horizon, gold when low, nearly white at noon
            {-0.05f, 1f, 0.42f, 0.22f}, {0.05f, 1f, 0.60f, 0.34f}, {0.18f, 1f, 0.79f, 0.52f}, {0.45f, 1f, 0.91f, 0.74f}, {0.9f, 1f, 0.97f, 0.90f}};

    /** Without a model of the air (vanilla's sky, a skybox): the color by height; returns how much light comes through. */
    static float byHeight(float sunY, float[] tint) {
        int i = 0;
        while (i < RAMP.length - 2 && sunY > RAMP[i + 1][0]) {
            i++;
        }
        float t = Mth.clamp((sunY - RAMP[i][0]) / (RAMP[i + 1][0] - RAMP[i][0]), 0f, 1f);
        for (int c = 0; c < 3; c++) {
            tint[c] = Mth.lerp(t, RAMP[i][c + 1], RAMP[i + 1][c + 1]);
        }
        return smoothstep(-0.06f, 0.06f, sunY) * Mth.lerp(Mth.clamp(sunY / 0.35f, 0f, 1f), 0.30f, 1f);
    }

    /** "Eyes adapt": the light round the sun is wider while looking past it and closes in while looking at it. */
    private static void gaze(float sunY) {
        long now = System.nanoTime();
        float dt = Mth.clamp((now - gazeNanos) / 1e9f, 0f, 0.25f);
        gazeNanos = now;
        float target = 1f;
        if (adapt) {
            var look = Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector();
            float c = look.x() * SunSource.dirX() + look.y() * sunY + look.z() * SunSource.dirZ();
            target = Mth.lerp(smoothstep(0.80f, 0.98f, c), 1.45f, 0.65f);
        }
        gaze += (target - gaze) * (1f - (float) Math.exp(-dt / 0.6f));
    }

    /** The light of the disc: far above white by day, a few times white on the horizon, 0 once the air lets none through. */
    public static float core() {
        return CORE * brightness * air;
    }

    /** The light round the disc at its edge. Falls much less towards the horizon than the disc's, or sunsets had none. */
    public static float glare() {
        return glare * brightness * (float) Math.pow(air, 0.2) * smoothstep(0f, 0.02f, air);
    }

    /** The color of its light, the largest channel 1. */
    public static float tint(int channel) {
        return TINT[channel];
    }

    /**
     * The two uniforms of {@code atmos_sunLight}.
     *
     * @param radius the drawn disc's angular radius (radians)
     * @param spread 1, or more round a sun larger than the family's own (vanilla's)
     * @param shape  out: radius, disc light, light round it, reach of that light
     * @param color  out: rgb the color, w how low the sun stands
     */
    public static void uniforms(float radius, float spread, float[] shape, float[] color) {
        shape[0] = radius;
        shape[1] = core();
        shape[2] = glare();
        shape[3] = width(spread);
        System.arraycopy(TINT, 0, color, 0, 3);
        color[3] = low;
    }

    /** How far the light round the disc reaches: more round a low sun, whose light more air spreads. */
    private static float width(float spread) {
        return Math.max(0.1f, spread * gaze * (1f + 0.6f * low));
    }

    private static volatile String drawnBy = "";
    private static long drawnFrame = -10;

    /** Called by the pass that draws the sun, for the test op {@code atmospheralib:sun}. */
    public static void drawnBy(String mod, long frame) {
        drawnBy = mod;
        drawnFrame = frame;
    }

    /** The mod that drew the sun in the last two frames, or "". */
    public static String drawnBy(long frame) {
        return frame - drawnFrame <= 2 ? drawnBy : "";
    }

    /** The angle from the sun's center (radians) past which it adds nothing. */
    public static float reach(float radius, float spread) {
        return radius + (glare() > 0f ? END * width(spread) : 0.01f);
    }
}
