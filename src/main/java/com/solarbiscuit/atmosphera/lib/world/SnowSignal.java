package com.solarbiscuit.atmosphera.lib.world;

/**
 * The blizzard at the camera, shared between the mods that show it (0.19.3), as {@link SandSignal} is for sandstorms:
 * Stratos states how much of a whiteout its snow makes, every frame its snow pass runs; Atmosphera's fog reads it, so it
 * whitens and closes in with the flakes. In return Atmosphera states how much of the distance its fog has taken over, and
 * Stratos's own haze then stays near the camera: one haze, not two.
 * <p>
 * Every call takes the frame number ({@code AtmosClient.frame()}). A value older than {@link SandSignal#KEPT} frames counts as
 * not given: a mod that is switched off, deferred to a shaderpack or gone is noticed by its silence. Plain values, no client
 * classes; render thread only.
 */
public final class SnowSignal {
    private static final long NEVER = Long.MIN_VALUE / 2;

    private static long snowFrame = NEVER;
    private static float level;
    private static long fogFrame = NEVER;
    private static float fogShare;

    private SnowSignal() {
    }

    /** Stratos: the eased whiteout at the camera, 0 (no snow, or a few flurries) to 1 (a full blizzard). */
    public static void set(long frame, float level) {
        snowFrame = frame;
        SnowSignal.level = unit(level);
    }

    /** Whether a weather mod draws the snow now, falling or not. When false, there is no whiteout to follow. */
    public static boolean live(long frame) {
        return fresh(snowFrame, frame);
    }

    /** The whiteout at the camera, 0 while {@link #live} is false. */
    public static float level(long frame) {
        return live(frame) ? level : 0f;
    }

    /** Atmosphera: the share of the whiteout its fog carries in the distance this frame, 0..1. */
    public static void setFogShare(long frame, float share) {
        fogFrame = frame;
        fogShare = unit(share);
    }

    /** How much of the distance another mod's fog covers, 0 when none does. */
    public static float fogShare(long frame) {
        return fresh(fogFrame, frame) ? fogShare : 0f;
    }

    /** The client leaves a level: nothing of its snow goes along. */
    public static void clear() {
        snowFrame = NEVER;
        fogFrame = NEVER;
        level = 0f;
        fogShare = 0f;
    }

    /** Limited to 0..1; not a number counts as 0. */
    private static float unit(float v) {
        return v >= 0f ? Math.min(v, 1f) : 0f;
    }

    private static boolean fresh(long at, long frame) {
        long age = frame - at;
        return age >= 0 && age <= SandSignal.KEPT;
    }
}
