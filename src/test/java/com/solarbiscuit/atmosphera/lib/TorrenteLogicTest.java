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

    /** Blocks NeoVoxy lifts the sea of its LODs: the pull of {@code lodWindowDepth}, seen from {@code eye} blocks above. */
    private static double neoVoxyLift(double eye, double trueDistance, double tapSpread) {
        return (0.1 + 0.002 * trueDistance + 0.5 * tapSpread) * eye / trueDistance;
    }

    /** 0.11.5 (NeoVoxy NVX-031): the mirror took the lifted sea of the LODs for an object and showed a dark ring. */
    @Test
    void mirrorNeverTakesTheLodSeaForAnObject() throws Exception {
        double planeError = 1.0 / 64; // the column field's heights are steps of 1/16 block: 62.875 for water at 62.8906
        double worst = 1e9;
        for (int renderDistance = 2; renderDistance <= 32; renderDistance++) {
            float start = Math.max(renderDistance * 16 - 8 - 36, 8);
            for (double eye = 0.1; eye < 320; eye *= 1.17) {
                for (double flat = start; flat < 20000; flat *= 1.07) {
                    double real = Math.hypot(flat, eye);
                    for (double spread = 0; spread <= 1; spread += 0.25) {
                        double lift = neoVoxyLift(eye, real, spread);
                        double pull = lift * real / eye;
                        float floor = (float) call("water.MirrorFloor", "at", null, (float) (eye - lift), (float) (real - pull), start);
                        worst = Math.min(worst, floor - lift - planeError);
                    }
                }
            }
        }
        assertTrue(worst > 0.02, "room left over the lifted sea: " + worst);
    }

    /** 0.11.5: near water as before; a block standing on far water still is an object from the heights a player walks at. */
    @Test
    void mirrorStillReflectsWhatStandsOnTheWater() throws Exception {
        assertEquals(0.05f, (float) call("water.MirrorFloor", "at", null, 28f, 60f, 84f));
        assertEquals(0.05f, (float) call("water.MirrorFloor", "at", null, 0f, 200f, 84f), 1e-6f);
        for (float distance = 84; distance < 3000; distance += 7) {
            assertTrue((float) call("water.MirrorFloor", "at", null, 28.7f, distance, 84f) < 0.32f, "at " + distance);
        }
    }

    /** 0.11.9 (T-21): the water plane on screen, against points of it looked up one by one. */
    @Test
    void planeViewAgreesWithPoints() throws Exception {
        java.util.Random random = new java.util.Random(7);
        org.joml.Vector4f v = new org.joml.Vector4f();
        int hidden = 0;
        for (int k = 0; k < 3000; k++) {
            float pitch = random.nextFloat() * 180f - 90f;
            float height = -0.1f - random.nextFloat() * (k % 2 == 0 ? 10f : 200f);
            float reach = 144f;
            org.joml.Matrix4f view = new org.joml.Matrix4f()
                    .perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512f)
                    .rotateX((float) Math.toRadians(pitch)).rotateY(random.nextFloat() * 6.28f);
            boolean visible = (Boolean) call("water.PlaneView", "visible", null, view, height, reach);
            boolean found = false;
            for (float x = -reach; x <= reach && !found; x += 6f) {
                for (float z = -reach; z <= reach && !found; z += 6f) {
                    view.transform(v.set(x, height, z, 1f));
                    found = v.w > 0f && Math.abs(v.x) < v.w && Math.abs(v.y) < v.w && v.z > -v.w;
                }
            }
            if (found) {
                assertTrue(visible, "a point is on screen, pitch " + pitch + ", height " + height);
            }
            if (!visible) {
                hidden++;
            }
        }
        assertTrue(hidden > 500, "looking up hides the plane: " + hidden);
        org.joml.Matrix4f lens = new org.joml.Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512f);
        assertFalse((Boolean) call("water.PlaneView", "visible", null, new org.joml.Matrix4f(lens).rotateX((float) Math.toRadians(-65)), -10f, 1536f));
        assertTrue((Boolean) call("water.PlaneView", "visible", null, new org.joml.Matrix4f(lens).rotateX((float) Math.toRadians(8)), -10f, 1536f));
        // farther below than vanilla draws: distant land is still seen there
        assertTrue((Boolean) call("water.PlaneView", "visible", null, new org.joml.Matrix4f(lens).rotateX((float) Math.toRadians(60)), -900f, 1536f));
    }
}
