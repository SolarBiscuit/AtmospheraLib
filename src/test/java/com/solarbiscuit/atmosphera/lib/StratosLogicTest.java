package com.solarbiscuit.atmosphera.lib;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stratos 0.7.0 "Dust": its functions that need no game, by reflection (Stratos is on the test runtime path only): the
 * precipitation map's bookkeeping, the drift's wrap, the gust fronts, the rain's slant, the shelter, the shares of the rain
 * kinds and the server effects.
 */
class StratosLogicTest {
    private static final String STRATOS = "com.solarbiscuit.atmosphera.stratos.";

    private static Object call(String type, String name, Object target, Object... args) throws Exception {
        for (Method m : Class.forName(STRATOS + type).getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length && fits(m.getParameterTypes(), args)) {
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

    private static boolean fits(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            Class<?> boxed = t == int.class ? Integer.class : t == double.class ? Double.class : t == float.class ? Float.class
                    : t == long.class ? Long.class : t == byte.class ? Byte.class : t == boolean.class ? Boolean.class : t;
            if (!boxed.isInstance(args[i])) {
                return false;
            }
        }
        return true;
    }

    private static double motion(String name, Object... args) throws Exception {
        return ((Number) call("client.SandMotion", name, null, args)).doubleValue();
    }

    // ---- the map ----------------------------------------------------------------------------------------------------

    private static final String GRID = "client.PrecipitationGrid";
    private static final String SNOWFALL = "client.Snowfall";

    // ---- 0.8.0: the snow line ------------------------------------------------------------------------------------------

    private static int line(int coldFrom, int low, int high, int floor, int[] asked) throws Exception {
        java.util.function.IntPredicate snows = y -> {
            asked[0]++;
            return y >= coldFrom;
        };
        for (Method m : Class.forName(STRATOS + GRID).getDeclaredMethods()) {
            if (m.getName().equals("findLine")) {
                return (int) m.invoke(null, snows, low, high, floor);
            }
        }
        throw new NoSuchMethodException("findLine");
    }

    private static double share(int line, double y, int floor) throws Exception {
        return ((Number) call(GRID, "share", null, line, y, floor)).doubleValue();
    }

    @Test
    void theSnowLineIsFoundToAStep() throws Exception {
        for (int floor : new int[] {-64, 0, -128}) {
            int[] asked = {0};
            assertEquals(0, line(Integer.MIN_VALUE, 64, 320, floor, asked), "snow at every height");
            assertEquals(1, asked[0], "one question for a cold biome");
            asked[0] = 0;
            assertEquals(255, line(1000, 64, 320, floor, asked), "rain at every height");
            assertEquals(2, asked[0], "two questions for a warm one");
            for (int cold = 65; cold <= 320; cold++) {
                asked[0] = 0;
                int line = line(cold, 64, 320, floor, asked);
                assertTrue(line > 0 && line < 255);
                assertEquals(cold, floor + 2 * line, 2.0, "cold from " + cold);
                assertTrue(asked[0] <= 10, asked[0] + " questions");
            }
        }
    }

    @Test
    void sleetLiesFourBlocksAroundTheLine() throws Exception {
        int line = (int) call(GRID, "lineOf", null, 120.0, -64);
        assertEquals(0.0, share(line, 118.0, -64), 1e-6);
        assertEquals(0.5, share(line, 120.0, -64), 1e-6);
        assertEquals(1.0, share(line, 122.0, -64), 1e-6);
        assertEquals(1.0, share(0, -1000.0, -64), 1e-6);
        assertEquals(0.0, share(255, 100000.0, -64), 1e-6);
        assertEquals(1, call(GRID, "lineOf", null, -5000.0, -64), "never one of the two ends");
        assertEquals(254, call(GRID, "lineOf", null, 5000.0, -64));
    }

    @Test
    void rainAndSnowAreLookedForAtTheCamerasHeight() throws Exception {
        Object grid = grid(0, 0);
        assertTrue((boolean) call(GRID, "fallsWithin", grid, 0.0, 0.0, 20.0, true, 60.0, 90.0, -64, true));
        assertFalse((boolean) call(GRID, "fallsWithin", grid, 0.0, 0.0, 20.0, true, 60.0, 90.0, -64, false), "not read yet");
        int line = (int) call(GRID, "lineOf", null, 120.0, -64);
        for (int slot; (slot = (int) call(GRID, "poll", grid)) >= 0; ) {
            call(GRID, "set", grid, slot, (byte) 2, line, 0);
        }
        double[][] cases = {{60, 90, 0, 1}, {100, 130, 1, 1}, {140, 180, 1, 0}}; // low, high, snow, rain
        for (double[] c : cases) {
            assertEquals(c[2] > 0, call(GRID, "fallsWithin", grid, 0.0, 0.0, 20.0, true, c[0], c[1], -64, false), "snow from " + c[0]);
            assertEquals(c[3] > 0, call(GRID, "fallsWithin", grid, 0.0, 0.0, 20.0, false, c[0], c[1], -64, false), "rain from " + c[0]);
        }
        assertEquals(1.0, ((Number) call(GRID, "snowShare", grid, 0, 0, 200.0, -64)).doubleValue(), 1e-6);
        call(GRID, "set", grid, (int) call(GRID, "slot", null, 0, 0), (byte) 4);
        assertEquals(0.0, ((Number) call(GRID, "snowShare", grid, 0, 0, 200.0, -64)).doubleValue(), 1e-6, "sand");
    }

    @Test
    void theTextureHoldsKindLineAndLight() throws Exception {
        Object grid = grid(0, 0);
        fill(grid);
        call(GRID, "takeDirtyRows", grid);
        int slot = (int) call(GRID, "slot", null, 2, 3);
        call(GRID, "set", grid, slot, (byte) 2, 200, 14);
        assertEquals(1L << 3, (long) call(GRID, "takeDirtyRows", grid));
        call(GRID, "set", grid, slot, (byte) 2, 200, 9);
        assertEquals(1L << 3, (long) call(GRID, "takeDirtyRows", grid), "another light alone is sent too");
        java.nio.ByteBuffer rows = java.nio.ByteBuffer.allocate(64 * 4);
        for (Method m : Class.forName(STRATOS + GRID).getDeclaredMethods()) {
            if (m.getName().equals("write")) {
                m.invoke(grid, rows, 3, 1);
            }
        }
        assertEquals(0, rows.remaining());
        assertEquals(2, rows.get(8));
        assertEquals((byte) 200, rows.get(9));
        assertEquals(9, rows.get(10));
    }

    // ---- 0.8.0: snowfall -----------------------------------------------------------------------------------------------

    private static double snow(String name, Object... args) throws Exception {
        return ((Number) call(SNOWFALL, name, null, args)).doubleValue();
    }

    @Test
    void snowLeansAtMostThirtyDegrees() throws Exception {
        double limit = Math.tan(Math.toRadians(30.0));
        for (float strength = 0f; strength <= 1f; strength += 0.05f) {
            for (float gust = 0f; gust <= 1f; gust += 0.25f) {
                for (float style : new float[] {0.6f, 1f, 1.4f}) {
                    double lean = snow("lean", strength, gust, style, 2f);
                    assertTrue(lean >= 0.0 && lean <= limit, "lean " + lean);
                }
            }
        }
        assertTrue(snow("lean", 0.1f, 0f, 1f, 1f) < Math.tan(Math.toRadians(5.0)), "calm air: nearly straight down");
        assertTrue(snow("lean", 1f, 0.6f, 1f, 1f) > Math.tan(Math.toRadians(28.0)), "a blizzard: near the limit");
        assertEquals(0.0, snow("lean", 1f, 1f, 1.4f, 0f), 1e-9, "wind at 0%");
    }

    @Test
    void burstsGrowWithTheWind() throws Exception {
        double before = -1.0;
        for (float strength = 0f; strength <= 1f; strength += 0.1f) {
            double now = snow("bursts", strength, 0.3f, 1f);
            assertTrue(now > before);
            before = now;
        }
        assertEquals(1.5, snow("bursts", 1f, 1f, 2f), 1e-6);
        assertEquals(0.0, snow("bursts", 1f, 1f, 0f), 1e-9);
    }

    @Test
    void theSnowsWrapMovesNoFlakeInAnyBox() throws Exception {
        java.lang.reflect.Field f = Class.forName(STRATOS + SNOWFALL).getDeclaredField("BOXES");
        f.setAccessible(true);
        for (int[] box : (int[][]) f.get(null)) {
            assertEquals(0.0, 192.0 % box[0], 1e-9, "the camera's place wraps at 192");
            for (int side : box) {
                for (int eighths = 6; eighths <= 10; eighths++) {
                    double boxes = 3840.0 * eighths / 8.0 / side;
                    assertEquals(Math.rint(boxes), boxes, 1e-9, "box " + side + ", pace " + eighths / 8.0);
                }
            }
        }
    }

    @Test
    void flakeCountsKeepTheirLimits() throws Exception {
        assertEquals(10000, call(SNOWFALL, "count", null, 10000, 1f, 1f, 1f));
        assertEquals(48000, call(SNOWFALL, "count", null, 16000, 1f, 1.6f, 2f));
        assertEquals(0, call(SNOWFALL, "count", null, 16000, 0f, 1f, 1f));
        for (int boxes = 2; boxes <= 3; boxes++) {
            int before = 0;
            for (int box = 0; box < 3; box++) {
                int end = (int) call(SNOWFALL, "boxEnd", null, 9999, boxes, box);
                assertTrue(end >= before && end <= 9999);
                before = end;
            }
            assertEquals(9999, call(SNOWFALL, "boxEnd", null, 9999, boxes, boxes - 1), "every flake has a box");
        }
    }

    @Test
    void iceGlittersOnlyInTheMorning() throws Exception {
        assertEquals(1.0, snow("morning", 1500L), 1e-6);
        for (long time : new long[] {6000L, 12000L, 18000L, 23000L}) {
            assertEquals(0.0, snow("morning", time), 1e-6, "time " + time);
        }
        assertEquals(snow("morning", 1500L), snow("morning", 1500L - 24000L * 3), 1e-9, "a day time below 0");
    }

    private static byte[] cut(boolean[] solid, int width, int height) throws Exception {
        for (Method m : Class.forName(STRATOS + "client.SnowSprites").getDeclaredMethods()) {
            if (m.getName().equals("cut")) {
                m.setAccessible(true);
                return (byte[]) m.invoke(null, solid, width, height);
            }
        }
        throw new NoSuchMethodException("cut");
    }

    private static int[] filled(byte[] cells) {
        int[] n = new int[8];
        for (int i = 0; i < cells.length; i++) {
            n[i % 128 / 16] += cells[i] != 0 ? 1 : 0;
        }
        return n;
    }

    @Test
    void pixelFlakesComeFromThePackOrAreBuiltIn() throws Exception {
        for (int n : filled(cut(new boolean[0], 0, 0))) {
            assertTrue(n >= 60, "a built-in flake fills some of its cell: " + n);
        }
        boolean[] full = new boolean[64 * 64];
        java.util.Arrays.fill(full, true);
        assertEquals(java.util.Arrays.toString(cut(new boolean[0], 0, 0)), java.util.Arrays.toString(cut(full, 64, 64)),
                "one solid picture holds no flakes");
        // eight flakes of two pixels side by side, and single pixels, which are not flakes
        boolean[] pack = new boolean[64 * 64];
        for (int i = 0; i < 8; i++) {
            pack[i * 8 * 64 + 5] = pack[i * 8 * 64 + 6] = true;
            pack[(i * 8 + 4) * 64 + 30] = true;
        }
        for (int n : filled(cut(pack, 64, 64))) {
            assertEquals(2 * 8 * 8, n, "2x1 pixels, 8 times as large");
        }
        assertTrue(pack[5], "the picture itself is not changed");
    }

    private static Object grid(int tx, int tz) throws Exception {
        Object grid = Class.forName(STRATOS + GRID).getConstructor().newInstance();
        call(GRID, "moveTo", grid, tx, tz);
        return grid;
    }

    /** Answers every queued reading with a kind worked out from the texel's own coordinates. */
    private static int fill(Object grid) throws Exception {
        int n = 0;
        for (int slot; (slot = (int) call(GRID, "poll", grid)) >= 0; n++) {
            call(GRID, "set", grid, slot, kindOf((int) call(GRID, "texelX", grid, slot), (int) call(GRID, "texelZ", grid, slot)));
        }
        return n;
    }

    private static byte kindOf(int tx, int tz) {
        return (byte) (1 + Math.floorMod(tx * 7 + tz * 13, 6));
    }

    private static void assertCorrect(Object grid, int tx, int tz) throws Exception {
        for (int z = tz - 32; z < tz + 32; z++) {
            for (int x = tx - 32; x < tx + 32; x++) {
                assertEquals(kindOf(x, z), (byte) call(GRID, "at", grid, x, z), "texel " + x + ", " + z);
            }
        }
        assertEquals((byte) 0, (byte) call(GRID, "at", grid, tx + 32, tz), "outside the window");
        assertEquals((byte) 0, (byte) call(GRID, "at", grid, tx, tz - 33), "outside the window");
    }

    @Test
    void mapReadsOnlyWhatComesIn() throws Exception {
        Object grid = grid(-3, 5);
        assertEquals(4096, fill(grid), "the first filling reads every texel");
        assertCorrect(grid, -3, 5);
        int[][] steps = {{-2, 5, 64}, {-2, 4, 64}, {-3, 3, 127}, {-13, 3, 640}, {60, 3, 4096}, {60, 900, 4096}};
        for (int[] s : steps) {
            call(GRID, "moveTo", grid, s[0], s[1]);
            assertEquals(s[2], fill(grid), "readings after the move to " + s[0] + ", " + s[1]);
            assertCorrect(grid, s[0], s[1]);
        }
    }

    @Test
    void mapFillsFromTheCameraOutwards() throws Exception {
        Object grid = grid(100, -100);
        int last = 0;
        for (int i = 0; i < 512; i++) {
            int slot = (int) call(GRID, "poll", grid);
            int dx = (int) call(GRID, "texelX", grid, slot) - 100;
            int dz = (int) call(GRID, "texelZ", grid, slot) + 100;
            int d = dx * dx + dz * dz;
            assertTrue(d >= last, "nearest first");
            last = d;
        }
        // The first frame's 512 readings cover the 26 blocks in which rain and grains are drawn.
        assertTrue(last > 7 * 7 * 2, "radius squared " + last);
    }

    @Test
    void unreadTexelsCountAsSnowOnlyWhenAsked() throws Exception {
        Object grid = grid(0, 0);
        byte snow = 3;
        byte none = 1;
        assertTrue((boolean) call(GRID, "within", grid, 1.0, 1.0, 20.0, snow, true));
        assertFalse((boolean) call(GRID, "within", grid, 1.0, 1.0, 20.0, snow, false));
        for (int slot; (slot = (int) call(GRID, "poll", grid)) >= 0; ) {
            call(GRID, "set", grid, slot, none);
        }
        assertFalse((boolean) call(GRID, "within", grid, 1.0, 1.0, 20.0, snow, true));
        int at = (int) call(GRID, "slot", null, 5, 0); // blocks 20 to 23
        call(GRID, "set", grid, at, snow);
        assertTrue((boolean) call(GRID, "within", grid, 1.0, 1.0, 20.0, snow, true));
        assertFalse((boolean) call(GRID, "within", grid, -1.0, 1.0, 20.0, snow, true));
        assertFalse((boolean) call(GRID, "anyStorm", grid));
        call(GRID, "set", grid, at, (byte) 6);
        assertTrue((boolean) call(GRID, "anyStorm", grid));
        call(GRID, "set", grid, at, none);
        assertFalse((boolean) call(GRID, "anyStorm", grid));
    }

    @Test
    void dustAloneIsAStormWithoutSand() throws Exception {
        Object grid = grid(0, 0);
        assertFalse((boolean) call(GRID, "anySand", grid));
        int at = (int) call(GRID, "slot", null, 3, 0);
        for (byte kind = 0; kind <= 6; kind++) { // unknown, none, rain, snow, sand, red sand, dust
            call(GRID, "set", grid, at, kind);
            assertEquals(kind == 4 || kind == 5, call(GRID, "anySand", grid), "kind " + kind);
            assertEquals(kind >= 4, call(GRID, "anyStorm", grid), "kind " + kind);
        }
        call(GRID, "set", grid, at, (byte) 5);
        call(GRID, "clear", grid);
        assertFalse((boolean) call(GRID, "anySand", grid));
        // sand that the window leaves behind counts no more
        call(GRID, "moveTo", grid, 0, 0);
        call(GRID, "set", grid, at, (byte) 4);
        call(GRID, "moveTo", grid, 40, 0);
        assertFalse((boolean) call(GRID, "anySand", grid));
    }

    @Test
    void onlyChangedRowsAreUploaded() throws Exception {
        Object grid = grid(0, 0);
        fill(grid);
        assertEquals(-1L, (long) call(GRID, "takeDirtyRows", grid));
        assertEquals(0L, (long) call(GRID, "takeDirtyRows", grid));
        int slot = (int) call(GRID, "slot", null, 1, -1);
        call(GRID, "set", grid, slot, (byte) call(GRID, "get", grid, slot));
        assertEquals(0L, (long) call(GRID, "takeDirtyRows", grid), "the same kind again changes nothing");
        call(GRID, "set", grid, slot, (byte) 0);
        assertEquals(1L << 63, (long) call(GRID, "takeDirtyRows", grid));
    }

    // ---- motion --------------------------------------------------------------------------------------------------------

    @Test
    void theDriftsWrapMovesNoGrainAndNoWall() throws Exception {
        double wrap = 3840.0;
        for (int eighths = 6; eighths <= 10; eighths++) {
            double tiles = wrap * eighths / 8.0 / 48.0;
            assertEquals(Math.rint(tiles), tiles, 1e-9, "grain speed " + eighths / 8.0);
        }
        double walls = wrap * 0.65 / 192.0;
        assertEquals(Math.rint(walls), walls, 1e-9);
        assertEquals(0.5, motion("wrap", 3840.5, wrap), 1e-9);
        assertEquals(3839.5, motion("wrap", -0.5, wrap), 1e-9);
    }

    @Test
    void frontsPassAboutThreeTimesAMinuteAndNeverJump() throws Exception {
        double phase = 0.3;
        float before = (float) motion("band", phase);
        int fronts = 0;
        boolean inside = false;
        double most = 0.0;
        for (int i = 0; i < 60 * 60; i++) { // a minute at 60 frames a second, standing still
            phase = motion("bandPhase", phase, 0.0, 1.0 / 60.0, 1.0);
            float now = (float) motion("band", phase);
            most = Math.max(most, Math.abs(now - before));
            assertTrue(now >= 0f && now <= 1f);
            if (now > 0.5f && !inside) {
                fronts++;
            }
            inside = now > 0.5f;
            before = now;
        }
        assertEquals(3, fronts);
        assertTrue(most < 0.03, "largest change in a frame " + most);
    }

    @Test
    void frontsStayPutForAWalkerAsFastAsThey() throws Exception {
        double phase = motion("bandPhase", 5.4, 4.8 * 0.1, 0.1, 1.0);
        assertEquals(5.4, phase, 1e-9);
        // 32 blocks downwind is a third of the way to the next front.
        assertEquals(5.4 + 32.0 / 96.0, motion("bandPhase", 5.4, 32.0, 0.0, 1.0), 1e-9);
        assertEquals(63.9, motion("bandPhase", 0.0, -9.6, 0.0, 1.0), 1e-9);
    }

    @Test
    void frontsAreADifferentDepthEachTime() throws Exception {
        Set<Integer> depths = new HashSet<>();
        for (int index = 0; index < 8; index++) {
            int inside = 0;
            for (int i = 0; i < 960; i++) {
                inside += motion("band", index + i / 960.0) > 0.0 ? 1 : 0;
            }
            double blocks = inside / 10.0;
            assertTrue(blocks >= 23.5 && blocks <= 48.5, "front " + index + " is " + blocks + " blocks deep");
            depths.add((int) blocks);
        }
        assertTrue(depths.size() >= 5, "depths " + depths);
    }

    @Test
    void rainLeansAtMostFifteenDegrees() throws Exception {
        double limit = Math.tan(Math.toRadians(15.0));
        double calm = motion("rainSlant", 0f, 0f, 1f);
        double storm = motion("rainSlant", 1f, 1f, 1.15f);
        assertTrue(calm > 0.02 && calm < 0.06, "calm " + calm);
        assertTrue(storm > 0.2 && storm <= limit + 1e-4, "storm " + storm);
        assertTrue(motion("rainSlant", 50f, 50f, 9f) <= limit + 1e-4);
    }

    /** AP-S3: the shader's tile, wrapped before and after the slant's shift: how many streaks are left near by at a height. */
    @Test
    void slantedRainIsAsDenseOverheadAsAtTheEye() {
        double slant = 0.268;
        int[] after = new int[3];
        int[] before = new int[3];
        double[] heights = {0.0, 21.0, -21.0};
        for (int h = 0; h < 3; h++) {
            for (int i = 0; i < 96; i++) {
                for (int j = 0; j < 96; j++) {
                    double shift = slant * heights[h];
                    double z = wrapped(j * 0.5);
                    after[h] += Math.hypot(wrapped(i * 0.5 - shift), z) < 23.0 ? 1 : 0;
                    before[h] += Math.hypot(wrapped(i * 0.5) - shift, z) < 23.0 ? 1 : 0;
                }
            }
        }
        for (int h = 1; h < 3; h++) {
            assertEquals(1.0, after[h] / (double) after[0], 0.01, "at height " + heights[h]);
            assertTrue(before[h] < before[0] * 0.97, "the old wrap thinned it: " + before[h] + " of " + before[0]);
        }
    }

    private static double wrapped(double v) {
        return v + 24.0 - Math.floor((v + 24.0) / 48.0) * 48.0 - 24.0;
    }

    @Test
    void hazeStaysInRuinsAndNotInHouses() throws Exception {
        assertEquals(0.0, motion("openness", 0, 15), 1e-6, "closed house, at a window");
        assertTrue(motion("openness", 1, 13) < 0.02, "a house with its door open");
        assertEquals(1.0, motion("openness", 4, 13), 1e-6, "a ruin with half a roof");
        assertEquals(1.0, motion("openness", 6, 14), 1e-6, "a small overhang");
        assertEquals(0.0, motion("openness", 0, 0), 1e-6, "a cave");
        assertTrue(motion("openness", 3, 6) < 0.4, "some way into a cave mouth");
    }

    // ---- the server ---------------------------------------------------------------------------------------------------

    private static String kind(double u, double drizzle, double light, double heavy) throws Exception {
        return call("server.WeatherModel", "kind", null, (float) u, (float) drizzle, (float) light, (float) heavy).toString();
    }

    private static double[] shares(double drizzle, double light, double heavy) throws Exception {
        double[] n = new double[4];
        for (int i = 0; i < 2000; i++) {
            switch (kind(i / 2000.0, drizzle, light, heavy)) {
                case "DRIZZLE" -> n[0]++;
                case "LIGHT_RAIN" -> n[1]++;
                case "HEAVY_RAIN" -> n[2]++;
                default -> n[3]++;
            }
        }
        for (int i = 0; i < 4; i++) {
            n[i] /= 2000.0;
        }
        return n;
    }

    @Test
    void everyRainKindKeepsItsShare() throws Exception {
        double[][] cases = {{0.2, 0.3, 0.15, 0.35}, {0.6, 0.6, 0.3, 0.0}, {1.0, 1.0, 1.0, 0.0}, {0.0, 0.0, 1.0, 0.0}, {0.0, 0.0, 0.0, 1.0}};
        for (double[] c : cases) {
            double sum = Math.max(1.0, c[0] + c[1] + c[2]);
            double[] got = shares(c[0], c[1], c[2]);
            for (int i = 0; i < 3; i++) {
                assertEquals(c[i] / sum, got[i], 0.002, "share " + i + " of " + c[0] + ", " + c[1] + ", " + c[2]);
            }
            assertEquals(c[3], got[3], 0.002);
        }
    }

    @Test
    void stormsAreForecastFromVanillasTimers() throws Exception {
        String model = "server.WeatherModel";
        assertFalse((boolean) call(model, "stormCertain", null, 1000, 0, true));
        assertTrue((boolean) call(model, "stormCertain", null, 1000, 5000, true));
        assertFalse((boolean) call(model, "stormCertain", null, 1000, 5000, false));
        assertTrue((boolean) call(model, "stormCertain", null, 1000, 900, false));
        assertFalse((boolean) call(model, "stormCertain", null, 5000, 900, false));
        assertFalse((boolean) call(model, "stormCertain", null, 1000, 900, true));
    }

    private static double effect(String name, Object... args) throws Exception {
        return ((Number) call("Sandstorm", name, null, args)).doubleValue();
    }

    @Test
    void stormEffectsKeepTheirLimits() throws Exception {
        assertEquals(-0.12, effect("slowdown", 1f, 1.0, 1f), 1e-9);
        assertEquals(-0.06, effect("slowdown", 0.5f, 1.0, 1f), 1e-9, "a dust storm: half");
        assertEquals(0.0, effect("slowdown", 1f, -1.0, 1f), 1e-9, "downwind");
        assertEquals(-0.4, effect("senseLoss", 1f, 1f), 1e-9);
        assertEquals(-0.2, effect("senseLoss", 0.5f, 1f), 1e-9, "a dust storm: half");
        assertEquals(-0.24, effect("senseLoss", 1f, 0f), 1e-9, "a storm without wind");
        assertEquals(0.0, effect("senseLoss", 0f, 1f), 1e-9);
        for (double w = 0.0; w <= 1.0; w += 0.01) {
            double steps = effect("senseLoss", 1f, (float) w) / 0.04;
            assertEquals(Math.rint(steps), steps, 1e-6);
        }
    }
}
