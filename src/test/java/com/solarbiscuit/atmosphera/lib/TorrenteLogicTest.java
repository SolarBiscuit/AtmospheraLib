package com.solarbiscuit.atmosphera.lib;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Torrente 0.10.0 "Caustic styles": what needs no game, by reflection (Torrente is on the test runtime path only): the
 * caustic style a water style asks for, what a style or puddle file may hold, and the patterns' gains.
 */
class TorrenteLogicTest {
    private static final String TORRENTE = "com.solarbiscuit.atmosphera.torrente.";

    private static Object call(String type, String name, Object target, Object... args) throws Exception {
        for (Method m : Class.forName(TORRENTE + type).getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                try {
                    return m.invoke(target, args);
                } catch (InvocationTargetException e) {
                    throw new AssertionError(name + " threw", e.getCause());
                }
            }
        }
        throw new NoSuchMethodException(type + "." + name);
    }

    private static Object constant(String type, String name) throws Exception {
        for (Object value : Class.forName(TORRENTE + type).getEnumConstants()) {
            if (((Enum<?>) value).name().equals(name)) {
                return value;
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object fallback() throws Exception {
        return Class.forName(TORRENTE + "style.WaterStyle").getField("FALLBACK").get(null);
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static Object style(JsonObject json, List<String> ignored) throws Exception {
        return call("style.WaterStyle", "fromJson", null, json, fallback(), ignored);
    }

    private static Object get(Object style, String field) throws Exception {
        return call("style.WaterStyle", field, style);
    }

    // ---- caustic styles ---------------------------------------------------------------------------------------------

    /** The shipped water styles, read from the sources: each names its caustic style and has no key that is not read. */
    @Test
    void shippedStylesNameTheirCaustics() throws Exception {
        for (Map.Entry<String, String> e : Map.of("atmosphera", "ATMOSPHERA", "celestial", "ATMOSPHERA", "lagoon", "TROPICAL",
                "nauticus", "NATURALE").entrySet()) {
            List<String> ignored = new ArrayList<>();
            Object style = style(json(shipped(e.getKey())), ignored);
            assertEquals(List.of(), ignored, e.getKey());
            assertSame(constant("style.CausticStyle", e.getValue()), get(style, "causticStyle"), e.getKey());
            assertSame(get(style, "causticStyle"),
                    call("style.Styles", "causticStyle", null, constant("TorrenteConfig$CausticPattern", "AUTO"), style));
            assertSame(constant("style.CausticStyle", "NATURALE"),
                    call("style.Styles", "causticStyle", null, constant("TorrenteConfig$CausticPattern", "NATURALE"), style));
        }
    }

    private static String shipped(String name) throws IOException {
        return Files.readString(Path.of(System.getProperty("atmos.test.root"), "Torrente", "src", "main", "resources", "assets",
                "torrente", "styles", name + ".json"), StandardCharsets.UTF_8);
    }

    @Test
    void missingOrUnknownCausticStyle() throws Exception {
        Object usual = constant("style.CausticStyle", "ATMOSPHERA");
        List<String> ignored = new ArrayList<>();
        assertSame(usual, get(style(json("{}"), ignored), "causticStyle"));
        assertEquals(List.of(), ignored, "a missing key is no mistake");
        assertSame(usual, get(style(json("{\"caustic_style\": \"pacific\"}"), ignored), "causticStyle"));
        assertSame(usual, get(style(json("{\"caustic_style\": 3}"), ignored), "causticStyle"));
        assertEquals(List.of("caustic_style", "caustic_style"), ignored);
        assertSame(constant("style.CausticStyle", "TROPICAL"), call("style.CausticStyle", "byKey", null, " Tropical "));
        assertNull(call("style.CausticStyle", "byKey", null, ""));
    }

    /** One layer's light stays the same however sharp a style is: gain times line width. Two layers never gain more. */
    @Test
    void gainFollowsTheWidthThatIsDrawn() throws Exception {
        for (Object pattern : Class.forName(TORRENTE + "style.CausticStyle").getEnumConstants()) {
            float soft = (float) call("style.CausticStyle", "gain", pattern, false, 1f);
            float softTwo = (float) call("style.CausticStyle", "gain", pattern, true, 1f);
            for (float sharpness : new float[] {0.25f, 1f, 2.5f, 4f}) {
                float gain = (float) call("style.CausticStyle", "gain", pattern, false, sharpness);
                float edge = (float) call("style.CausticStyle", "edge", pattern, sharpness);
                assertEquals(soft / sharpness, gain * edge, 1e-5f, pattern + " at " + sharpness);
                float two = (float) call("style.CausticStyle", "gain", pattern, true, sharpness);
                assertTrue(two / softTwo <= gain / soft + 1e-6f, pattern + " at " + sharpness);
            }
        }
        Object usual = constant("style.CausticStyle", "ATMOSPHERA");
        assertEquals(1f, (float) call("style.CausticStyle", "gain", usual, true, 2.5f), 1e-6f, "as before 0.10.0");
        assertEquals(0.4f, (float) call("style.CausticStyle", "edge", usual, 2.5f), 1e-6f, "as before 0.10.0");
    }

    // ---- style files ------------------------------------------------------------------------------------------------

    @Test
    void wrongAndUnknownKeysAreNamedAndKeepTheFallback() throws Exception {
        List<String> ignored = new ArrayList<>();
        Object style = style(json("{\"_comment\": \"x\", \"opacity\": \"thick\", \"water_color\": 5, "
                + "\"absorption\": [1, 2], \"foam\": 0.25, \"wave_normal\": 1}"), ignored);
        assertEquals(List.of("water_color", "opacity", "absorption", "wave_normal"), ignored);
        assertEquals(get(fallback(), "opacity"), get(style, "opacity"));
        assertArrayEquals((float[]) get(fallback(), "absorption"), (float[]) get(style, "absorption"));
        assertEquals(0.25f, get(style, "foam"));
    }

    @Test
    void stylesShareNoArrays() throws Exception {
        Object a = style(json("{}"), new ArrayList<>());
        Object b = style(json("{}"), new ArrayList<>());
        for (String field : List.of("waterColor", "absorption", "fogColor", "shallowColor", "causticTint", "deepColor",
                "crestColor")) {
            assertNotSame(get(a, field), get(b, field), field);
            assertNotSame(get(fallback(), field), get(a, field), field);
            assertArrayEquals((float[]) get(fallback(), field), (float[]) get(a, field), field);
        }
    }

    // ---- puddle files -----------------------------------------------------------------------------------------------

    @Test
    void puddleFiles() throws Exception {
        List<String> surfaces = new ArrayList<>(List.of("a:b"));
        List<String> never = new ArrayList<>(List.of("c:d"));
        assertEquals(0, merge("{\"surfaces\": [\" minecraft:dirt_path \"], \"never\": [\"#minecraft:ice\"]}", surfaces, never));
        assertEquals(List.of("a:b", "minecraft:dirt_path"), surfaces);
        assertEquals(List.of("c:d", "#minecraft:ice"), never);
        // "replace" as text, an entry that is a number, a list that is not one: left out and counted, nothing emptied
        assertEquals(3, merge("{\"replace\": \"true\", \"surfaces\": [7, \"e:f\"], \"never\": \"x:y\"}", surfaces, never));
        assertEquals(List.of("a:b", "minecraft:dirt_path", "e:f"), surfaces);
        assertEquals(0, merge("{\"replace\": true, \"never\": [\"g:h\"]}", surfaces, never));
        assertTrue(surfaces.isEmpty());
        assertEquals(List.of("g:h"), never);
    }

    private static int merge(String text, List<String> surfaces, List<String> never) throws Exception {
        return (int) call("water.PuddleTable", "merge", null, json(text), surfaces, never);
    }

    // ---- puddle table (0.11.2) -------------------------------------------------------------------------------------

    private static final byte NAMED_NO = 1;
    private static final byte NAMED_YES = 2;

    private static Object known(byte... entries) throws Exception {
        Constructor<?> c = Class.forName(TORRENTE + "water.PuddleTable$Known").getDeclaredConstructor(byte[].class);
        c.setAccessible(true);
        return c.newInstance((Object) entries);
    }

    private static boolean holds(Object known, int id, Predicate<String> rule) throws Exception {
        return (boolean) call("water.PuddleTable$Known", "holds", known, id, "state", rule);
    }

    @Test
    void puddleEntriesWinOverTheRule() throws Exception {
        Object known = known((byte) 0, NAMED_YES, NAMED_NO);
        Predicate<String> never = s -> {
            throw new AssertionError("a named state must not be tested");
        };
        assertTrue(holds(known, 1, never));
        assertFalse(holds(known, 2, never));
    }

    @Test
    void puddleRuleRunsOncePerStateAndOnlyWhenAsked() throws Exception {
        AtomicInteger tests = new AtomicInteger();
        Predicate<String> yes = s -> tests.incrementAndGet() > 0;
        Predicate<String> no = s -> tests.incrementAndGet() < 0;
        Object known = known(new byte[1000]);
        assertEquals(0, tests.get());
        assertTrue(holds(known, 5, yes));
        assertTrue(holds(known, 5, no));
        assertFalse(holds(known, 6, no));
        assertFalse(holds(known, 6, yes));
        assertEquals(2, tests.get());
    }

    @Test
    void puddleStatesWithoutAnIdAreNotStored() throws Exception {
        Object known = known(new byte[4]);
        for (int id : new int[]{-1, 0, 4, 99}) {
            assertTrue(holds(known, id, s -> true));
            assertFalse(holds(known, id, s -> false));
        }
    }

    @Test
    void puddleRemeshOnlyWhenTheEntriesChange() throws Exception {
        Object known = known((byte) 0, NAMED_YES, (byte) 0);
        holds(known, 2, s -> true); // what mesh threads worked out is no change
        assertTrue((boolean) call("water.PuddleTable$Known", "sameEntries", known, (Object) new byte[]{0, NAMED_YES, 0}));
        assertFalse((boolean) call("water.PuddleTable$Known", "sameEntries", known, (Object) new byte[]{0, NAMED_YES, NAMED_NO}));
        assertFalse((boolean) call("water.PuddleTable$Known", "sameEntries", known, (Object) new byte[]{0, NAMED_YES}));
    }
}
