package com.solarbiscuit.atmosphera.lib.world;

/**
 * The sandstorm at the camera, shared between the mods that show it (0.17.10): Stratos states how strong its storm is and
 * what blows, every frame its sand pass runs; Atmosphera's fog and Gale's spindrift read it, so they rise and fall with the
 * grains. In return Atmosphera states how much of the distance its fog has taken over, and Stratos's own haze then stays
 * near the camera: one haze, not two.
 * <p>
 * Every call takes the frame number ({@code AtmosClient.frame()}). A value older than {@link #KEPT} frames counts as not
 * given: a mod that is switched off, deferred to a shaderpack or gone is noticed by its silence. Plain values, no client
 * classes; render thread only.
 */
public final class SandSignal {
    /** Frames a value stays valid. The fog is computed before this frame's sand pass, so readers see the last frame's. */
    static final int KEPT = 2;
    private static final long NEVER = Long.MIN_VALUE / 2;

    private static long stormFrame = NEVER;
    private static float level;
    private static SandRule.Kind kind = SandRule.Kind.NONE;
    private static long fogFrame = NEVER;
    private static float fogShare;

    private SandSignal() {
    }

    /** Stratos: the eased storm level at the camera (0..1; 0 while nothing blows) and what blows. */
    public static void set(long frame, float level, SandRule.Kind kind) {
        stormFrame = frame;
        SandSignal.level = level >= 0f ? Math.min(level, 1f) : 0f;
        SandSignal.kind = kind;
    }

    /** Whether a weather mod draws the sandstorms now, storm or not. When false, readers use an estimate of their own. */
    public static boolean live(long frame) {
        return fresh(stormFrame, frame);
    }

    /** The storm's level at the camera, 0 while {@link #live} is false. */
    public static float level(long frame) {
        return live(frame) ? level : 0f;
    }

    /** What blows at the camera, or blew last while the storm settles; NONE while {@link #live} is false. */
    public static SandRule.Kind kind(long frame) {
        return live(frame) ? kind : SandRule.Kind.NONE;
    }

    /** Atmosphera: the share of the storm its fog carries in the distance this frame, 0..1. */
    public static void setFogShare(long frame, float share) {
        fogFrame = frame;
        fogShare = share >= 0f ? Math.min(share, 1f) : 0f;
    }

    /** How much of the distance another mod's fog covers, 0 when none does. */
    public static float fogShare(long frame) {
        return fresh(fogFrame, frame) ? fogShare : 0f;
    }

    /** The client leaves a level: nothing of its storm goes along. */
    public static void clear() {
        stormFrame = NEVER;
        fogFrame = NEVER;
        level = 0f;
        fogShare = 0f;
        kind = SandRule.Kind.NONE;
    }

    private static boolean fresh(long at, long frame) {
        long age = frame - at;
        return age >= 0 && age <= KEPT;
    }
}
