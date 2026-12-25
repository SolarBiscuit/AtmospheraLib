package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lumis 0.20.0: distant light color worked out once per section gives the picture the loop of 0.19 gave (by reflection, as {@link LumisLogicTest}). */
class LumisFarCellsTest {
    private static final String COLOR = "com.solarbiscuit.atmosphera.lumis.color.";
    private static final int B = 16;
    private static Class<?> cellsType;
    private static Class<?> sumsType;
    private static Constructor<?> cells;

    @BeforeAll
    static void find() throws Exception {
        FamilyBoot.boot();
        cellsType = Class.forName(COLOR + "FarCells");
        sumsType = Class.forName(COLOR + "FarCells$Sums");
        cells = cellsType.getConstructor(int[].class);
    }

    private static Object cells(int... emitters) throws Exception {
        return cells.newInstance((Object) emitters);
    }

    private static void add(Object section, Object sums, int ox, int oy, int oz) throws Exception {
        cellsType.getMethod("addTo", sumsType, int.class, int.class, int.class).invoke(section, sums, ox, oy, oz);
    }

    private static Object sums(String method, Object sums) throws Exception {
        return sumsType.getMethod(method).invoke(sums);
    }

    private static void write(Object sums, byte[] out) throws Exception {
        sumsType.getMethod("write", byte[].class).invoke(sums, (Object) out);
    }

    private static boolean same(Object one, Object other) throws Exception {
        return (boolean) cellsType.getMethod("same", cellsType).invoke(one, other);
    }

    /** FarHue.compute as it was until 0.19 (LegacyCode/Lumis/0.19-far-hue-splat), for all sections' emitters together. */
    private static byte[] before(int[][] lists, int ox, int oy, int oz) {
        float[] w = new float[B * B * B], co = new float[w.length], cg = new float[w.length], best = new float[w.length];
        for (int[] e : lists) {
            for (int i = 0; i < e.length; i += 4) {
                int ex = e[i] - ox, ey = e[i + 1] - oy, ez = e[i + 2] - oz, level = e[i + 3] >>> 16 & 15;
                for (int z = Math.max(0, Math.floorDiv(ez - level, 16)); z <= Math.min(B - 1, Math.floorDiv(ez + level, 16)); z++) {
                    for (int y = Math.max(0, Math.floorDiv(ey - level, 16)); y <= Math.min(B - 1, Math.floorDiv(ey + level, 16)); y++) {
                        for (int x = Math.max(0, Math.floorDiv(ex - level, 16)); x <= Math.min(B - 1, Math.floorDiv(ex + level, 16)); x++) {
                            float dx = Math.max(0, Math.max(x * 16 - ex, ex - (x * 16 + 16)));
                            float dy = Math.max(0, Math.max(y * 16 - ey, ey - (y * 16 + 16)));
                            float dz = Math.max(0, Math.max(z * 16 - ez, ez - (z * 16 + 16)));
                            float pred = level - (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                            if (pred > 0f) {
                                int t = (z * B + y) * B + x;
                                w[t] += pred;
                                co[t] += pred * (byte) (e[i + 3] >>> 8) / 63f;
                                cg[t] += pred * (byte) e[i + 3] / 63f;
                                best[t] = Math.max(best[t], pred);
                            }
                        }
                    }
                }
            }
        }
        byte[] out = new byte[w.length * 4];
        for (int t = 0; t < w.length; t++) {
            if (w[t] > 0f) {
                out[t * 4] = (byte) Math.round(Math.max(0f, Math.min(1f, co[t] / w[t] * 0.25f + 0.5f)) * 255f);
                out[t * 4 + 1] = (byte) Math.round(Math.max(0f, Math.min(1f, cg[t] / w[t] * 0.25f + 0.5f)) * 255f);
                out[t * 4 + 2] = (byte) 255;
                out[t * 4 + 3] = (byte) Math.round(Math.min(1f, best[t] / 15f) * 255f);
            }
        }
        return out;
    }

    /** Sections of LOD 0 to 4 in and round the brick at (ox, oy, oz), from one emitter to a sea of them. */
    private static int[][] sections(Random r, int n, int ox, int oy, int oz) {
        int[][] all = new int[n][];
        for (int s = 0; s < n; s++) {
            int lod = r.nextInt(5), size = 32 << lod;
            int x = Math.floorDiv(ox - 40 + r.nextInt(336), size) * size, y = Math.floorDiv(oy - 40 + r.nextInt(336), size) * size;
            int z = Math.floorDiv(oz - 40 + r.nextInt(336), size) * size;
            int count = r.nextInt(3) == 0 ? 1 + r.nextInt(8) : 200 + r.nextInt(1800);
            int[] e = new int[count * 4];
            for (int i = 0; i < count; i++) {
                e[i * 4] = x + (r.nextInt(32) << lod);
                e[i * 4 + 1] = y + (r.nextInt(count > 8 ? 2 : 32) << lod);
                e[i * 4 + 2] = z + (r.nextInt(32) << lod);
                e[i * 4 + 3] = 1 + r.nextInt(15) << 16 | (r.nextInt(127) - 63 & 255) << 8 | r.nextInt(127) - 63 & 255;
            }
            all[s] = e;
        }
        return all;
    }

    @Test
    void theColorsAreThoseOfTheOldLoop() throws Exception {
        Random r = new Random(20);
        Object sums = sumsType.getConstructor().newInstance();
        byte[] now = new byte[B * B * B * 4];
        for (int round = 0; round < 40; round++) {
            int ox = (r.nextInt(9) - 4) * 256, oy = (r.nextInt(3) - 1) * 256, oz = (r.nextInt(9) - 4) * 256;
            int[][] all = sections(r, 1 + r.nextInt(12), ox, oy, oz);
            byte[] was = before(all, ox, oy, oz);
            Object[] made = new Object[all.length];
            for (int i = 0; i < made.length; i++) {
                made[i] = cells(all[i].clone());
            }
            for (int again = 0; again < 2; again++) { // the second time from the kept share
                sums("clear", sums);
                for (Object c : made) {
                    add(c, sums, ox, oy, oz);
                }
                write(sums, now);
                for (int i = 0; i < now.length; i++) {
                    assertTrue(Math.abs((was[i] & 255) - (now[i] & 255)) <= 1, "round " + round + ", byte " + i);
                }
            }
        }
    }

    @Test
    void aSectionMeshedAgainWithTheSameLightsIsTheSame() throws Exception {
        int[] e = sections(new Random(3), 1, 0, 0, 0)[0];
        int[] moved = e.clone();
        moved[1]++;
        int[] recolored = e.clone();
        recolored[3] ^= 1;
        Object one = cells(e);
        assertTrue(same(one, cells(e.clone())));
        assertFalse(same(one, cells(moved)));
        assertFalse(same(one, cells(recolored)));
        assertFalse(same(one, null));
        assertTrue((boolean) cellsType.getMethod("isEmpty").invoke(cells()));
    }

    @Test
    void aBrickWithoutLightSaysSo() throws Exception {
        Object sums = sumsType.getConstructor().newInstance();
        sums("clear", sums);
        add(cells(1000, 0, 0, 15 << 16), sums, 0, 0, 0);
        assertFalse((boolean) sums("any", sums));
        add(cells(260, 8, 8, 15 << 16), sums, 0, 0, 0);
        assertTrue((boolean) sums("any", sums), "a light beside the brick reaches into it");
        byte[] out = new byte[B * B * B * 4];
        write(sums, out);
        assertEquals(Math.round(11f / 15f * 255f), out[15 * 4 + 3] & 255);
    }
}
