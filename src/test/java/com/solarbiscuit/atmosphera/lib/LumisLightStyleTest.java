package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lumis 0.20.0: the styles change hues, Vivid nothing, and the flicker stays small and near (by reflection, as {@link LumisLogicTest}). */
class LumisLightStyleTest {
    private static final String COLOR = "com.solarbiscuit.atmosphera.lumis.color.";
    private static Method apply;
    private static Method flicker;

    @BeforeAll
    static void find() throws Exception {
        FamilyBoot.boot();
        apply = Class.forName(COLOR + "LightStyle").getDeclaredMethod("apply", float[].class, String.class);
        apply.setAccessible(true);
        flicker = Class.forName(COLOR + "ColoredLightFlicker").getDeclaredMethod("at", double.class, double.class, double.class, double.class,
                double.class, float.class, float.class, float.class);
        flicker.setAccessible(true);
    }

    private static float[] style(String name, float[] rgb, String key) throws Exception {
        for (Object style : apply.getDeclaringClass().getEnumConstants()) {
            if (((Enum<?>) style).name().equals(name)) {
                return (float[]) apply.invoke(style, rgb, key);
            }
        }
        throw new AssertionError(name);
    }

    private static float flicker(double x, double d2, double seconds, float strength, float red, float blue) throws Exception {
        return (float) flicker.invoke(null, x, 4.0, 5.0, d2, seconds, strength, red, blue);
    }

    private static float chroma(float[] c) {
        float l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
        return (Math.max(c[0], Math.max(c[1], c[2])) - Math.min(c[0], Math.min(c[1], c[2]))) / l;
    }

    @Test
    void vividIsTheLookSoFar() throws Exception {
        float[] any = {1.4f, 0.9f, 0.3f};
        assertSame(any, style("VIVID", any, "torch"));
        assertSame(any, style("VIVID", any, ""));
    }

    @Test
    void naturalIsSofterAndFantasyRicher() throws Exception {
        float[][] colors = {{0.4f, 0.9f, 2.1f}, {1.7f, 0.5f, 1.2f}, {0.5f, 1.3f, 0.4f}, {1.5f, 0.9f, 0.4f}};
        for (float[] c : colors) {
            float vivid = chroma(c), natural = chroma(style("NATURAL", c, "")), fantasy = chroma(style("FANTASY", c, ""));
            assertTrue(natural < vivid && vivid < fantasy, natural + " " + vivid + " " + fantasy);
            for (float v : style("FANTASY", c, "")) {
                assertTrue(v >= 0f);
            }
        }
        float[] white = style("FANTASY", new float[]{1f, 1f, 1f}, "");
        assertArrayEquals(new float[]{1f, 1f, 1f}, white, 1e-5f);
    }

    @Test
    void firelightWaversALittleNearTheCameraOnly() throws Exception {
        assertEquals(1f, flicker(3, 100, 12.5, 0f, 1.4f, 0.4f), "off");
        assertEquals(1f, flicker(3, 97 * 97, 12.5, 1f, 1.4f, 0.4f), "far away");
        assertEquals(1f, flicker(3, 100, 12.5, 1f, 0.4f, 1.4f), 1e-6f, "blue light");
        float low = 2f, high = 0f;
        for (int i = 0; i < 2000; i++) {
            float f = flicker(3, 100, i * 0.05, 1f, 1.4f, 0.4f);
            low = Math.min(low, f);
            high = Math.max(high, f);
        }
        assertTrue(low >= 0.75f && high <= 1.25f && high - low > 0.2f, low + " to " + high);
        // the clock starts again after an hour, the position after 4096 blocks, both without a jump
        assertEquals(flicker(3, 100, 0, 1f, 1.4f, 0.4f), flicker(3, 100, 3600, 1f, 1.4f, 0.4f), 1e-3f);
        assertEquals(flicker(3, 100, 7, 1f, 1.4f, 0.4f), flicker(4099, 100, 7, 1f, 1.4f, 0.4f), 1e-3f);
    }
}
