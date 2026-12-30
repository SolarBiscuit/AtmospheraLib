package com.solarbiscuit.atmosphera.lib;

import com.google.gson.JsonParser;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lumis 0.20.10 (LR-18, LR-19, LR-21): what makes the light colors be worked out again, and what does not. By reflection. */
class LumisColorsKeptTest {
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

    private static long print(List<?> states) throws Exception {
        IntFunction<Object> byId = states::get;
        return (long) method("color.EmitterColors", "fingerprint", IntFunction.class, int.class).invoke(null, byId, states.size());
    }

    @Test
    void theFingerprintSeesEveryChangeOfTheNumbering() throws Exception {
        List<Object> states = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            states.add(i % 50 == 7 ? null : new Object());
        }
        long first = print(states);
        assertEquals(first, print(new ArrayList<>(states)), "the same states in the same order");
        List<Object> more = new ArrayList<>(states);
        more.add(new Object());
        assertNotEquals(first, print(more), "one more");
        more.set(500, null);
        assertNotEquals(first, print(more), "one more id, unused");
        List<Object> swapped = new ArrayList<>(states);
        java.util.Collections.swap(swapped, 3, 4);
        assertNotEquals(first, print(swapped), "two swapped");
        List<Object> other = new ArrayList<>(states);
        other.set(499, new Object());
        assertNotEquals(first, print(other), "another last one");
        assertNotEquals(0L, print(List.of()));
    }

    /** The settings screen saves the whole file, and Forge then hands out a new list with the same text. */
    @Test
    void anEqualScaleListRestartsNothing() throws Exception {
        Object option = Class.forName(LUMIS + "LumisConfig").getField("emitterScale").get(null);
        Method refresh = method("color.EmitterScale", "refresh");
        Field rules = field("color.EmitterScale", "rules");
        Field restart = field("color.ColoredLight", "restartPending");
        Field recolor = field("color.ColoredLight", "recolorPending");
        boolean recolorBefore = recolor.getBoolean(null);
        rules.set(null, null);
        refresh.invoke(null);
        restart.setBoolean(null, false);
        recolor.setBoolean(null, false);
        Object parsed = rules.get(null);
        Method parse = method("color.EmitterScale", "parse", List.class);
        List<?> now = (List<?>) option.getClass().getMethod("get").invoke(option);
        rules.set(null, parse.invoke(null, new ArrayList<>(now)));
        refresh.invoke(null);
        assertFalse(restart.getBoolean(null), "an equal list that is another object");
        for (List<String> old : List.of(List.<String>of(), List.of("minecraft:lantern=0.5"))) {
            rules.set(null, parse.invoke(null, old));
            refresh.invoke(null);
            assertTrue(restart.getBoolean(null), "a changed list: " + old);
            restart.setBoolean(null, false);
        }
        assertFalse(recolor.getBoolean(null), "a scale changes no color");
        rules.set(null, parsed);
        recolor.setBoolean(null, recolorBefore);
    }

    /** Coral light comes and goes with every world. */
    @Test
    void coralLeavesTheColorsAlone() throws Exception {
        Field restart = field("color.ColoredLight", "restartPending");
        Field recolor = field("color.ColoredLight", "recolorPending");
        boolean before = recolor.getBoolean(null);
        recolor.setBoolean(null, false);
        restart.setBoolean(null, false);
        ((Runnable) field("coral.CoralLight", "onChange").get(null)).run();
        assertTrue(restart.getBoolean(null));
        assertFalse(recolor.getBoolean(null));
        restart.setBoolean(null, false);
        recolor.setBoolean(null, before);
    }

    @Test
    void oneBadPackEntryLosesOnlyItself() throws Exception {
        Method read = method("color.PackColors", "read", com.google.gson.JsonObject.class, String.class, Map.class, Map.class);
        Map<ResourceLocation, float[]> exact = new HashMap<>();
        Map<String, float[]> prefix = new HashMap<>();
        read.invoke(null, JsonParser.parseString("{\"colors\":{\"a:one\":\"#FF0000\",\"a:bad\":{\"x\":1},\"a:list\":[\"#FFFFFF\"],"
                + "\"a:nothing\":null,\"a:word\":\"blurple\",\"no id at all\":\"dark\",\"b:*\":\"neutral\",\"a:two\":\"dark\"}}").getAsJsonObject(),
                "test", exact, prefix);
        assertEquals(java.util.Set.of(new ResourceLocation("a:one"), new ResourceLocation("a:two")), exact.keySet());
        assertEquals(java.util.Set.of("b:"), prefix.keySet());
    }
}
