package com.solarbiscuit.atmosphera.lib;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gale 0.12.0 {@code BendProfile}: two blocks of a plant that share a vertex store the same weight for it, whatever the
 * column's height and wherever a chunk section's border cuts it, seeing only what the mesher's slice holds. By
 * reflection: Gale is on the test runtime path only.
 */
class GaleBendTest {
    private static Method reachDown, blockCode, weight, growingWeight, store, petalCode;

    @BeforeAll
    static void find() throws Exception {
        Class<?> type = Class.forName("com.solarbiscuit.atmosphera.gale.waving.BendProfile");
        reachDown = type.getMethod("reachDown", int.class);
        blockCode = type.getMethod("blockCode", int.class, int.class, int.class, boolean.class);
        weight = type.getMethod("weight", int.class, float.class);
        growingWeight = type.getMethod("growingWeight", int.class, float.class);
        store = type.getMethod("store", float.class);
        petalCode = type.getMethod("petalCode", float.class, float.class, float.class, int.class, int.class);
    }

    /** The code the mesher stores for a vertex: block {@code i} of a column of {@code height} rooted at {@code rootY}. */
    private static int code(int i, int height, int rootY, boolean growing, float y) throws Exception {
        int localY = rootY + i & 15;
        int below = Math.min(i, (int) reachDown.invoke(null, localY));
        int above = Math.min(height - 1 - i, 2);
        // the slice: two blocks past the section
        assertTrue(localY - below >= -2 && localY + above <= 17, "reads outside the slice");
        int block = (int) blockCode.invoke(null, below, above, localY, growing);
        assertTrue(block > 0 && block <= 15, "block code " + block);
        int stored = (int) store.invoke(null, (float) (growing ? growingWeight : weight).invoke(null, block, y));
        assertTrue(stored >= 1 && stored <= 15, "stored " + stored);
        return stored;
    }

    @Test
    void sharedVerticesAgree() throws Exception {
        for (boolean growing : new boolean[] {false, true}) {
            for (int height = 1; height <= 8; height++) {
                for (int rootY = 0; rootY < 16; rootY++) {
                    for (int i = 0; i + 1 < height; i++) {
                        assertEquals(code(i, height, rootY, growing, 1f), code(i + 1, height, rootY, growing, 0f),
                                "joint " + i + " of " + height + " at " + rootY + (growing ? " growing" : ""));
                    }
                }
            }
        }
    }

    @Test
    void topsBendMoreThanBases() throws Exception {
        for (int height = 1; height <= 3; height++) {
            for (int rootY = 0; rootY < 16; rootY++) {
                assertEquals(1, code(0, height, rootY, false, 0f), "the root stays");
                int previous = 1;
                for (int i = 0; i < height; i++) {
                    int top = code(i, height, rootY, false, 1f);
                    assertTrue(top > previous, "joint " + i + " of " + height + " at " + rootY);
                    previous = top;
                }
            }
        }
        // the first joint of a 3-block crop moves under a fifth of its top
        assertTrue((float) weight.invoke(null, blockCode.invoke(null, 0, 2, 5, false), 1f) < 0.3f);
        assertEquals(1.5f, (float) weight.invoke(null, blockCode.invoke(null, 2, 0, 7, false), 1f), 1e-6f);
        assertEquals(1f, (float) weight.invoke(null, blockCode.invoke(null, 0, 0, 5, false), 1f), 1e-6f);
    }

    /** 0.13.1: sugar cane leans as a straight rod, far less than a crop, and its joints stay closed at any height. */
    @Test
    void stiffStalksLeanStraightAndLittle() throws Exception {
        Method stiff = Class.forName("com.solarbiscuit.atmosphera.gale.waving.BendProfile")
                .getMethod("stiffWeight", int.class, float.class);
        for (int height = 1; height <= 8; height++) {
            for (int rootY = 0; rootY < 16; rootY++) {
                int joint = 1; // the code of the edge below: the root stays
                for (int i = 0; i < height; i++) {
                    int localY = rootY + i & 15;
                    int block = (int) blockCode.invoke(null, Math.min(i, (int) reachDown.invoke(null, localY)),
                            Math.min(height - 1 - i, 2), localY, false);
                    String at = "block " + i + " of " + height + " at " + rootY;
                    assertEquals(joint, (int) store.invoke(null, (float) stiff.invoke(null, block, 0f)), at);
                    joint = (int) store.invoke(null, (float) stiff.invoke(null, block, 1f));
                    if (height <= 3) {
                        assertEquals(i + 2, joint, at + " is on the line");
                    }
                    assertTrue((float) stiff.invoke(null, block, 1f) < 0.33f, at + " moves little");
                }
            }
        }
    }

    @Test
    void petalsOfOneFlowerAgreeOnTheirEdges() throws Exception {
        // northwest quarter (center corner 1, 1), northeast (0, 1), southwest (1, 0), southeast (0, 0)
        for (float t = 0f; t <= 1f; t += 0.125f) {
            assertEquals(petalCode.invoke(null, 1f, 0.94f, t, 1, 1), petalCode.invoke(null, 0f, 0.94f, t, 0, 1));
            assertEquals(petalCode.invoke(null, 1f, 0.94f, t, 1, 0), petalCode.invoke(null, 0f, 0.94f, t, 0, 0));
            assertEquals(petalCode.invoke(null, t, 0.94f, 1f, 1, 1), petalCode.invoke(null, t, 0.94f, 0f, 1, 0));
            assertEquals(petalCode.invoke(null, t, 0.94f, 1f, 0, 1), petalCode.invoke(null, t, 0.94f, 0f, 0, 0));
        }
        assertEquals(2, petalCode.invoke(null, 1f, 0.94f, 1f, 1, 1), "the flower's center stays");
        assertEquals(15, petalCode.invoke(null, 0f, 0.94f, 0f, 1, 1), "the outer corner moves most");
        assertEquals(2, petalCode.invoke(null, 0f, 0f, 0f, 1, 1), "the stem's foot stays");
    }
}
