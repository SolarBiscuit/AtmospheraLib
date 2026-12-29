package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lumis 0.18.0: the rain mist and the logic behind its bug fixes, on the real classes (by reflection: Lumis is on the test
 * runtime path only). Audit ids: docs/Research/General/2026-12-20-deep-dive/LUMIS-AUDIT-2026-12-20.md.
 */
class LumisLogicTest {
    private static final String LUMIS = "com.solarbiscuit.atmosphera.lumis.";

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    private static Method method(String type, String name, Class<?>... args) throws Exception {
        Method m = Class.forName(LUMIS + type).getDeclaredMethod(name, args);
        m.setAccessible(true);
        return m;
    }

    private static Field field(String type, String name) throws Exception {
        Field f = Class.forName(LUMIS + type).getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static float weight(float rain, boolean spell, float intensity) throws Exception {
        return (float) method("atmosphere.RainMist", "weight", float.class, boolean.class, float.class)
                .invoke(null, rain, spell, intensity);
    }

    private static float factor(float option, float weight) throws Exception {
        return (float) method("atmosphere.RainMist", "factor", float.class, float.class).invoke(null, option, weight);
    }

    @Test
    void vanillaRainAtFullIsThePictureOf017() throws Exception {
        for (float rain : new float[] {0f, 0.25f, 0.7f, 1f}) {
            assertEquals(1f + 2f * rain, factor(1f, weight(rain, false, 0f)), 1e-6f, "rain " + rain);
        }
    }

    @Test
    void theOptionScalesOnlyWhatRainAdds() throws Exception {
        assertEquals(1f, factor(0f, 1f));
        assertEquals(2f, factor(0.5f, 1f));
        assertEquals(4f, factor(1.5f, 1f));
        assertEquals(1f, factor(1.5f, 0f), "dry");
    }

    @Test
    void aDrizzleAddsAboutHalfAndAStormNoMoreThanRain() throws Exception {
        assertEquals(0.5f, weight(1f, true, 0.4f), 1e-6f);
        assertEquals(1f, weight(1f, true, 0.8f), 1e-6f);
        assertEquals(1f, weight(1f, true, 1f));
        assertEquals(0f, weight(1f, true, 0f), "a dry spell of a weather mod counts, not the rain level");
        assertEquals(0f, weight(1f, true, Float.NaN));
        assertEquals(0f, weight(-1f, false, 0f));
    }

    /** Lumis 0.20.9: the mist went out in one frame when the sunlight ended; no step of the sun may take more than a little. */
    @Test
    void theMistFadesThroughDuskAtEveryMoon() throws Exception {
        Method share = method("atmosphere.MistFade", "share", float.class, float.class, float.class, float.class, float.class);
        Method ramp = method("sun.SunModel", "smoothstep", float.class, float.class, float.class);
        for (float moon = 0f; moon <= 1f; moon += 0.25f) {
            float last = 1f;
            for (float sun = 0.2f; sun > -0.3f; sun -= 0.0005f) { // about two ticks
                float moonLight = sun < 0f ? 0.25f * moon * (float) ramp.invoke(null, 0.0349f, 0.1392f, -sun) : 0f;
                float now = (float) share.invoke(null, sun, moonLight, 1f, 1f, 1f);
                assertEquals(last, now, 0.01f, "moon " + moon + ", sun height " + sun);
                last = now;
            }
            assertEquals(moon > 0f ? 1f : 0f, last, 1e-6f, "at night, moon " + moon);
        }
        assertEquals(1f, (float) share.invoke(null, 0f, 0f, 1f, 1f, 1f), 1e-6f, "sun on the horizon");
        assertEquals(0f, (float) share.invoke(null, 1f, 0f, 1f, 1f, 0f), "in a cave");
        assertEquals(0f, (float) share.invoke(null, 1f, 0f, 0f, 1f, 1f), "sun shafts off");
        assertEquals(0f, (float) share.invoke(null, -1f, 0.25f, 1f, 0f, 1f), "moon shafts off");
    }

    @Test
    void lightmapGradingRoundsAndKeepsANeutralColor() throws Exception {
        Method clamp = method("lightmap.LightmapGrader", "clamp", float.class);
        for (int c = 0; c <= 255; c++) {
            assertEquals(c, clamp.invoke(null, c * 0.99999f), "level " + c);
        }
        assertEquals(255, clamp.invoke(null, 1e9f));
        assertEquals(0, clamp.invoke(null, -3f));
        assertEquals(0, clamp.invoke(null, Float.NaN));
    }

    /** CN-X-3 (Lumis 0.18.5): the bloom's sun core covers the drawn sun, so it has to grow and shrink with it. */
    @Test
    void theBloomsSunFollowsTheSkyModsSun() throws Exception {
        Method scale = method("post.LensEffects", "sunScale", boolean.class, float.class);
        assertEquals(1f, scale.invoke(null, true, (float) Math.toRadians(0.75 * 1.0)), "100% is the picture of 0.18.3");
        assertEquals(0.5f, (float) scale.invoke(null, true, (float) Math.toRadians(0.75 * 0.5)), 1e-6f);
        assertEquals(2f, (float) scale.invoke(null, true, (float) Math.toRadians(0.75 * 2.0)), 1e-6f);
        assertEquals(1f, scale.invoke(null, false, (float) Math.atan(0.075)), "vanilla's sun keeps its core");
    }

    /** Plays frames through the lightmap watch: how long it says the grading is missing, in seconds, at its worst. */
    private static double missing(double[] frameSeconds, boolean graded) throws Exception {
        Method next = method("lightmap.LightmapGrader", "missingSince", long.class, long.class, long.class, long.class);
        long now = -5_000_000_000L; // nanoTime may be negative, and passes 0 here
        long since = now;
        long look = now;
        long gradedAt = 0L;
        double worst = 0.0;
        for (double seconds : frameSeconds) {
            gradedAt = graded ? now + 1_000_000L : gradedAt; // the update comes early in the frame
            now += (long) (seconds * 1e9);
            since = (long) next.invoke(null, since, look, gradedAt, now);
            look = now;
            worst = Math.max(worst, (now - since) / 1e9);
        }
        return worst;
    }

    private static double[] frames(int count, double seconds) {
        double[] out = new double[count];
        java.util.Arrays.fill(out, seconds);
        return out;
    }

    /** CN-LUM-1 (Lumis 0.18.6): the first frame in a world compiles shaders for seconds; that is no replaced lightmap. */
    @Test
    void oneLongFrameIsNoReplacedLightmap() throws Exception {
        assertTrue(missing(new double[] {10.0}, true) < 3.0, "graded, then a long compile");
        assertTrue(missing(new double[] {10.0}, false) < 3.0, "a long frame before the first update");
        assertTrue(missing(new double[] {10.0, 0.016, 10.0, 0.016, 10.0}, false) < 3.0);
        assertTrue(missing(frames(100, 0.5), true) < 3.0, "slow, but graded every frame");
    }

    @Test
    void aReplacedLightmapIsStillReportedAfterThreeSecondsOfPlay() throws Exception {
        assertTrue(missing(frames(150, 1.0 / 60.0), false) < 3.0, "2.5 s");
        assertTrue(missing(frames(200, 1.0 / 60.0), false) > 3.0, "3.3 s at 60 frames a second");
        assertTrue(missing(frames(1000, 1.0 / 300.0), false) > 3.0, "3.3 s at 300 frames a second");
        assertTrue(missing(frames(40, 0.5), false) > 3.0, "slow play takes 30 frames");
    }

    @Test
    void leavingAWorldForgetsItsGrading() throws Exception {
        field("lightmap.LightmapGrader", "gradedValid").setBoolean(null, true);
        field("lightmap.LightmapGrader", "gradedAt").setLong(null, 5L);
        field("lightmap.LightmapGrader", "expectedSince").setLong(null, 5L);
        method("lightmap.LightmapGrader", "leaveLevel").invoke(null);
        assertFalse(field("lightmap.LightmapGrader", "gradedValid").getBoolean(null));
        assertEquals(0L, field("lightmap.LightmapGrader", "gradedAt").getLong(null));
        assertEquals(0L, field("lightmap.LightmapGrader", "expectedSince").getLong(null));
    }

    @Test
    void farSectionKeysAreApartInTheWholeWorld() throws Exception {
        Method key = method("color.FarHue", "sectionKey", int.class, int.class, int.class, int.class);
        Set<Object> seen = new HashSet<>();
        int border = 30_000_000 / 32;
        int n = 0;
        for (int lod : new int[] {0, 4}) {
            for (int x : new int[] {-border, -border + (1 << 20), -1, 0, 1, border}) {
                for (int y : new int[] {-2, 0, 9}) {
                    for (int z : new int[] {-border, -1, 0, 1, border}) {
                        seen.add(key.invoke(null, lod, x, y, z));
                        n++;
                    }
                }
            }
        }
        assertEquals(n, seen.size());
    }

    @Test
    void emitterScaleReadsOnlyNumbers() throws Exception {
        Object rules = method("color.EmitterScale", "parse", List.class).invoke(null,
                List.of("a:lamp=0", "a:nan=NaN", "a:text=abc", "a:big=9", "b:*=0.5", "a:x_*_y=0.25"));
        Method exact = rules.getClass().getDeclaredMethod("exact");
        exact.setAccessible(true);
        assertEquals(java.util.Map.of("a:lamp", 0f, "a:big", 2f), exact.invoke(rules));
    }

    @Test
    void coralLevelsAreReadStrictly() throws Exception {
        Class<?> levels = Class.forName(LUMIS + "coral.CoralLight$Levels");
        Method decode = levels.getDeclaredMethod("decode", net.minecraft.network.FriendlyByteBuf.class);
        decode.setAccessible(true);
        for (int bad : new int[] {-1, 4097, Integer.MAX_VALUE}) {
            net.minecraft.network.FriendlyByteBuf buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
            buf.writeVarInt(bad);
            InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> decode.invoke(null, buf));
            assertTrue(e.getCause() instanceof io.netty.handler.codec.DecoderException, String.valueOf(e.getCause()));
        }
        net.minecraft.network.FriendlyByteBuf buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        buf.writeVarInt(1);
        buf.writeResourceLocation(new net.minecraft.resources.ResourceLocation("minecraft", "tube_coral"));
        buf.writeByte(6);
        decode.invoke(null, buf);
        assertEquals(0, buf.readableBytes());
    }
}
