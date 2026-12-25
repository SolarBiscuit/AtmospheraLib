package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Gale 0.14.0: how leaves fall and drift, without a game (by reflection, as {@link LumisLogicTest}). */
class GaleLeafFallTest {
    private static final String LEAVES = "com.solarbiscuit.atmosphera.gale.leaves.";
    private static Class<?> ways;

    @BeforeAll
    static void boot() throws Exception {
        FamilyBoot.boot();
        ways = Class.forName(LEAVES + "Leaf$Way", false, GaleLeafFallTest.class.getClassLoader());
    }

    private static Object call(String type, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = Class.forName(LEAVES + type).getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    private static float speed(float strength) throws Exception {
        return (float) call("Leaf", "speed", new Class<?>[]{float.class}, strength);
    }

    private static float sink(Object way, float phase) throws Exception {
        return (float) call("Leaf", "sink", new Class<?>[]{ways, float.class}, way, phase);
    }

    private static float rate(float strength) throws Exception {
        return (float) call("LeafFall", "windRate", new Class<?>[]{float.class}, strength);
    }

    @Test
    void windCarriesLeavesAndTearsMoreOff() throws Exception {
        assertEquals(0f, speed(0f));
        assertEquals(0f, speed(-1f));
        assertTrue(speed(0.4f) > 0.03f && speed(0.4f) < 0.07f, "a breeze: about a block a second");
        assertTrue(speed(1f) > 0.12f && speed(1f) < 0.25f, "a storm: about four blocks a second");
        assertEquals(speed(1.5f), speed(9f), "never faster than the storm");
        assertEquals(0.5f, rate(0f));
        assertEquals(1f, rate(0.4f), 0.01f);
        assertTrue(rate(1f) > 3f && rate(5f) < 6f);
    }

    @Test
    void everyLeafComesDown() throws Exception {
        for (Object way : ways.getEnumConstants()) {
            float all = 0f;
            for (int i = 0; i < 64; i++) {
                float s = sink(way, i * 0.1f);
                assertTrue(s > 0f, way + " never rises by itself");
                all += s / 64f;
            }
            assertTrue(all > 0.7f && all < 1.4f, way + " " + all);
        }
    }

    @Test
    void allThreeWaysOccurAndStormsTumble() throws Exception {
        int[] calm = new int[3];
        int[] storm = new int[3];
        for (int i = 0; i < 1000; i++) {
            calm[((Enum<?>) call("Leaf", "way", new Class<?>[]{float.class, float.class}, i / 1000f, 0f)).ordinal()]++;
            storm[((Enum<?>) call("Leaf", "way", new Class<?>[]{float.class, float.class}, i / 1000f, 1f)).ordinal()]++;
        }
        for (int n : calm) {
            assertTrue(n >= 200);
        }
        assertTrue(storm[1] > 2 * calm[1] && storm[0] > 0 && storm[2] > 0);
    }

    @Test
    void needlesByName() throws Exception {
        for (String name : new String[]{"spruce_leaves", "snowy_pine_leaves", "fir_needles", "red_cedar_leaves"}) {
            assertTrue((boolean) call("LeafFall", "needles", new Class<?>[]{String.class}, name), name);
        }
        for (String name : new String[]{"oak_leaves", "firefly_leaves", "pineapple_leaves", "azalea_leaves"}) {
            assertFalse((boolean) call("LeafFall", "needles", new Class<?>[]{String.class}, name), name);
        }
    }
}
