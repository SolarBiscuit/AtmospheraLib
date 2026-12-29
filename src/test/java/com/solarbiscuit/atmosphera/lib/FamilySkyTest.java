package com.solarbiscuit.atmosphera.lib;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Atmosphera 0.19.0, by reflection as {@link FamilyPureFunctionsTest}: the sky mod is on the runtime path only. */
class FamilySkyTest {
    private static final String MOD = "com.solarbiscuit.atmosphera.atmosphera.";

    private static Object call(String type, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = Class.forName(MOD + type).getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    private static Object field(String type, String name) throws Exception {
        Field field = Class.forName(MOD + type).getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object part(Object record, String name) throws Exception {
        Method method = record.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(record);
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static Object night(String text) throws Exception {
        return call("sky.NightSky", "parse", new Class<?>[] {String.class, JsonObject.class}, "test", json(text));
    }

    @Test
    void aNightPhotosNumbersAreInRangeWhateverAPackWrites() throws Exception {
        Object bad = night("{'image':'a:b.jpg','fov':0,'tint':[9,-1,0.5],'exposure':1e999,'weight':-3}".replace('\'', '"'));
        assertEquals(5f, part(bad, "fov"));
        assertArrayEquals(new float[] {4f, 0f, 0.5f}, (float[]) part(bad, "tint"));
        assertEquals(1f, part(bad, "exposure"));
        assertEquals(0f, part(bad, "weight"));
        assertEquals(false, part(bad, "milkyWay"));
        assertThrows(InvocationTargetException.class, () -> night("{\"image\":\"a:b.jpg\",\"tint\":[1,2]}"));
    }

    /** 2026-12-26: two shipped style files were all zero bytes after a power cut; the game only warned and drew the plain sky. */
    @Test
    void everyShippedNightStyleCanBeReadAndHasItsPicture() throws Exception {
        for (String id : List.of("violet_core", "linealis", "amethyst", "teal_dusk", "frosted_space", "electric_blue", "arch", "ember")) {
            String text = new String(resource("/assets/atmosphera/night_styles/" + id + ".json"), java.nio.charset.StandardCharsets.UTF_8);
            Object meta = night(text);
            assertEquals(true, part(meta, "dome"), id);
            ResourceLocation image = (ResourceLocation) part(meta, "image");
            java.awt.image.BufferedImage picture = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                    resource("/assets/" + image.getNamespace() + "/" + image.getPath())));
            assertEquals(json(text).get("width").getAsInt(), picture.getWidth(), id);
            assertEquals(picture.getWidth(), picture.getHeight(), id);
        }
    }

    /** Atmosphera 0.25.13: the two renamed night skies are converted in the config and in a saved profile, and nothing else is. */
    @Test
    void renamedNightSkiesKeepTheirPlaceInSavedSettings() throws Exception {
        Class<?> mod = Class.forName("com.solarbiscuit.atmosphera.atmosphera.Atmosphera", false, FamilySkyTest.class.getClassLoader());
        java.lang.reflect.Field field = mod.getDeclaredField("NIGHT_SKY_VALUE");
        field.setAccessible(true);
        java.util.regex.Pattern old = (java.util.regex.Pattern) field.get(null);
        java.lang.reflect.Method name = mod.getDeclaredMethod("nightSkyName", String.class);
        name.setAccessible(true);
        for (String[] c : new String[][] {{"\tnight_style = \"SILVER_RIVER\"", "LINEALIS"}, {"\tnight_style = \"FROST\"", "FROSTED_SPACE"},
                {"\"sky.night_style\" = \"frost\"", "FROSTED_SPACE"}}) {
            java.util.regex.Matcher m = old.matcher("[sky]\r\n\t#   FROST: pale blue\r\n\tnight_styles = true\r\n" + c[0] + "\r\n");
            assertTrue(m.find(), c[0]);
            assertEquals(c[1], name.invoke(null, m.group(2)));
            Class<?> style = Class.forName("com.solarbiscuit.atmosphera.atmosphera.sky.NightSky$Style");
            assertTrue(java.util.Arrays.stream(style.getEnumConstants()).anyMatch(s -> ((Enum<?>) s).name().equals(c[1])), c[1]);
        }
        for (String kept : List.of("\tnight_style = \"FROSTED_SPACE\"", "\t#night_style = \"FROST\"", "\tnight_style = \"EMBER\"", "\tother_style = \"FROST\"")) {
            assertEquals(false, old.matcher(kept).find(), kept);
        }
    }

    private static byte[] resource(String path) throws Exception {
        try (java.io.InputStream in = FamilySkyTest.class.getResourceAsStream(path)) {
            assertTrue(in != null, path);
            return in.readAllBytes();
        }
    }

    /** AR-19: a picture of the whole sky says so; a resource pack's older style without the key stays a patch. */
    @Test
    void aNightPictureIsADomeOnlyWhenItSaysSo() throws Exception {
        assertEquals(false, part(night("{\"image\":\"a:b.jpg\",\"tint\":[1,1,1]}"), "dome"));
        assertEquals(false, part(night("{\"image\":\"a:b.jpg\",\"tint\":[1,1,1],\"projection\":\"flat\"}"), "dome"));
        assertEquals(true, part(night("{\"image\":\"a:b.jpg\",\"tint\":[1,1,1],\"projection\":\"dome\"}"), "dome"));
    }

    /**
     * AR-19: the shader's place in the picture, p = (h.z t.x - h.x t.y, h.x t.x + h.z t.y) times the angle over the rim's, as in
     * {@code SkyGlsl.sky_photo}: the photo's side (the picture's bottom, where grow_nightsky.py puts it) lands on the night's
     * bearing, nothing is mirrored, and the horizon lies inside the rim.
     */
    @Test
    void theDomesPhotoSideFacesTheNightsBearing() throws Exception {
        for (int bearing = 0; bearing < 360; bearing += 15) {
            double b = Math.toRadians(bearing);
            float[] out = new float[16];
            call("sky.NightSky", "placeDome", new Class<?>[] {float[].class, float[].class},
                    new float[] {(float) (0.7 * Math.sin(b)), 0.71f, (float) (0.7 * Math.cos(b))}, out);
            double hx = Math.sin(b);
            double hz = Math.cos(b);
            assertEquals(0.0, hz * out[0] - hx * out[1], 1e-6);
            assertEquals(1.0, hx * out[0] + hz * out[1], 1e-6);
            // A quarter turn to the right of the photo (clockwise from above: north, east) is the picture's right side.
            double rx = -hz;
            double rz = hx;
            assertEquals(1.0, rz * out[0] - rx * out[1], 1e-6);
            assertEquals(90.0 / 93.0, Math.PI / 2 * out[3], 1e-6);
        }
    }

    @Test
    void theNightsOwnPhotoGoesBackToItsPlaceAfterAForcedOne() throws Exception {
        Object[] meta = (Object[]) field("sky.NightSky", "META");
        for (int i = 0; i < meta.length; i++) {
            meta[i] = night("{\"image\":\"a:b.jpg\",\"tint\":[1,1,1]}");
        }
        Class<?> style = Class.forName(MOD + "sky.NightSky$Style");
        Object[] styles = style.getEnumConstants();
        Class<?>[] types = {style, int.class, long.class};
        float[] center = (float[]) field("sky.NightSky", "CENTER");
        long later = 24000L * 200; // not the first period, whose place a forced photo takes
        Object own = call("sky.NightSky", "choose", types, styles[0], 1234, later);
        float[] place = center.clone();
        call("sky.NightSky", "choose", types, styles[styles.length - 1], 1234, later);
        assertFalse(java.util.Arrays.equals(place, center), "the forced photo has a place of its own");
        assertEquals(own, call("sky.NightSky", "choose", types, styles[0], 1234, later));
        assertArrayEquals(place, center);
        // a photo that cannot be decoded: a classic night, and no other night changes
        boolean[] failed = (boolean[]) field("sky.NightSky", "FAILED");
        failed[(int) own] = true;
        assertEquals(-1, call("sky.NightSky", "choose", types, styles[0], 1234, later));
        failed[(int) own] = false;
    }

    /** 0.20.0 (CN-ATM-1): what the sky draws and what water mirrors is one size, and the lib takes it at every setting. */
    @Test
    void theSunsImageFollowsItsSize() throws Exception {
        Class<?>[] types = {double.class};
        assertEquals((float) Math.toRadians(0.75), call("sky.SkyPass", "discRadius", types, 1.0));
        assertEquals((float) Math.toRadians(0.375), call("sky.SkyPass", "discRadius", types, 0.5));
        assertEquals((float) Math.toRadians(1.5), call("sky.SkyPass", "discRadius", types, 2.0));
    }

    /** 0.20.0 (CN-ATM-5): mist round sunrise only, below day time 0 too. */
    @Test
    void morningMistIsRoundSunriseOnly() throws Exception {
        Class<?>[] types = {long.class};
        for (long day : new long[] {0L, 24000L * 7, -24000L, -24000L * 7}) {
            assertEquals(1f, call("air.AirFog", "dawn", types, day));
            assertEquals(0.5f, call("air.AirFog", "dawn", types, day + 1250));
            assertEquals(0.5f, call("air.AirFog", "dawn", types, day + 23250));
            for (long t = 2500; t <= 22500; t += 500) {
                assertEquals(0f, call("air.AirFog", "dawn", types, day + t), "time " + (day + t));
            }
        }
    }

    @Test
    void theNightPhotoLoadsOnceTheSunIsLow() throws Exception {
        Class<?>[] types = {float.class};
        assertEquals(false, call("sky.NightSky", "loadNow", types, 0.9f));
        assertEquals(true, call("sky.NightSky", "loadNow", types, 0.1f));
        assertEquals(true, call("sky.NightSky", "loadNow", types, -1f));
        assertEquals(true, call("sky.NightSky", "loadNow", types, Float.NaN));
    }

    private static int meteors(boolean sporadic, float shower, boolean forced) throws Exception {
        int seen = 0;
        for (int i = 0; i < 2400; i++) { // ten minutes, four looks a second
            call("sky.SkyEvents", "fillMeteors", new Class<?>[] {double.class, long.class, long.class, float.class, boolean.class,
                    float.class, boolean.class}, i / 4.0, 3L, 77L, 1f, sporadic, shower, forced);
            seen += (int) field("sky.SkyEvents", "meteorCount");
        }
        return seen;
    }

    @Test
    void aForcedMeteorShowerShowsWithMeteorsOff() throws Exception {
        assertEquals(0, meteors(false, 0f, false));
        assertEquals(0, meteors(false, 1f, false));
        int few = meteors(true, 0f, false);
        int forced = meteors(false, 1f, true);
        assertTrue(few > 0 && forced > 5 * few, few + " sporadic, " + forced + " forced");
    }

    @Test
    void theAurorasDriftIsWholeWhenItsClockWraps() throws Exception {
        long period = (long) field("sky.SkyGlsl", "DRIFT_SECONDS");
        int rates = 0;
        for (Field f : Class.forName(MOD + "sky.SkyGlsl").getDeclaredFields()) {
            if (f.getType() != String.class || !Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            f.setAccessible(true);
            String code = (String) f.get(null);
            int from = code.indexOf("vec3 sky_nightfx(");
            if (from < 0) {
                continue;
            }
            code = code.substring(from, code.indexOf("vec3 sky_nebula(", from));
            Matcher m = Pattern.compile("\\b(?:t|u_Fx\\[6\\]\\.x) \\* ([^,)]*)").matcher(code);
            while (m.find()) {
                assertTrue(m.group(1).matches("\\(\\d+\\.0 / " + period + "\\.0"), "a rate that is not n / " + period + ": " + m.group());
                rates++;
            }
        }
        assertEquals(5, rates);
    }

    @Test
    void theSunlightTableRefusesNumbersThatAreNone() throws Exception {
        call("sky.SkyModel", "build", new Class<?>[0]);
        Class<?>[] types = {double.class, float.class, float[].class};
        float[] out = new float[3];
        assertEquals(true, call("sky.SkyModel", "sunlight", types, 0.2, 1f, out));
        assertEquals(false, call("sky.SkyModel", "sunlight", types, 0.2, Float.NaN, out));
        assertEquals(false, call("sky.SkyModel", "sunlight", types, Double.NaN, 1f, out));
        call("sky.SkyModel", "zenith", new Class<?>[] {float.class, float[].class}, Float.NaN, out);
        assertArrayEquals(new float[3], out);
    }

    @Test
    void oneBadBiomeNameCostsThatNameOnly() throws Exception {
        FamilyBoot.withRegistries(() -> Class.forName("net.minecraft.core.registries.Registries")); // for the biome tags
        Object entry = call("air.AirData", "parse", new Class<?>[] {ResourceLocation.class, JsonObject.class},
                new ResourceLocation("atmosphera", "air/test.json"),
                json("{\"biomes\":[\"minecraft:swamp\",\"Not A Biome\",{},\"\",\"#forge:is_swamp\"],\"tint\":7}"));
        assertEquals(List.of(new ResourceLocation("minecraft", "swamp")), part(entry, "ids"));
        assertEquals(1, ((List<?>) part(entry, "tags")).size());
        assertEquals(1f, part(part(entry, "profile"), "tint"));
    }
}
