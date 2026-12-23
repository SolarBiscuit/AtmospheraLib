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
