package com.solarbiscuit.atmosphera.lib.compat.dh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Distances from Distant Horizons' depth, for both directions it stores (DH 3.4 reversed it: the clouds and the haze were gone). */
class DhDepthTest {
    private static final float NEAR = 7.5f;
    private static final float FAR = 8192f;

    /** The depth a renderer writes with these terms at a distance. */
    private static float written(float m22, float m23, float distance) {
        return ((-m22 * distance + m23) / distance) * 0.5f + 0.5f;
    }

    @Test
    void forward() {
        float m22 = -(FAR + NEAR) / (FAR - NEAR);
        float m23 = -2f * FAR * NEAR / (FAR - NEAR);
        DhDepth depth = new DhDepth();
        depth.projection(m22, m23);
        assertFalse(depth.reversed());
        assertEquals(1e9f, depth.distance(1f), "no LOD");
        for (float d : new float[] {10f, 100f, 1000f}) {
            assertEquals(d, depth.distance(written(m22, m23, d)), d * 0.01f);
        }
        float[] slot = new float[4];
        depth.write(slot);
        assertEquals(NEAR, slot[0], 0.01f);
        assertEquals(FAR, slot[1], 20f);
        assertEquals(0f, slot[3], "as mods built for older libs read it");
        DhDepth planes = new DhDepth();
        planes.planes(NEAR, FAR);
        assertEquals(depth.distance(0.99f), planes.distance(0.99f), 0.1f);
    }

    /** A compile-time constant would be copied into the mods, and they would keep this text when the lib is updated (0.23.3). */
    @Test
    void modsReadTheTextFromTheLib() throws Exception {
        for (Class<?> c : new Class<?>[] {DhDepth.class, DhBridge.class, com.solarbiscuit.atmosphera.lib.compat.lod.LodHost.class}) {
            String file = "/" + c.getName().replace('.', '/') + ".class";
            try (java.io.InputStream in = c.getResourceAsStream(file)) {
                org.objectweb.asm.tree.ClassNode node = new org.objectweb.asm.tree.ClassNode();
                new org.objectweb.asm.ClassReader(in).accept(node, org.objectweb.asm.ClassReader.SKIP_CODE);
                org.objectweb.asm.tree.FieldNode glsl = node.fields.stream().filter(f -> f.name.equals("GLSL")).findFirst().orElseThrow();
                assertEquals(null, glsl.value, c.getSimpleName());
            }
        }
    }

    /** RenderUtil.setClipPlanes of DH 3.4.0 with REVERSE_Z. */
    @Test
    void reversed() {
        float m22 = NEAR / (FAR - NEAR);
        float m23 = NEAR * FAR / (FAR - NEAR);
        DhDepth depth = new DhDepth();
        depth.projection(m22, m23);
        assertTrue(depth.reversed());
        assertEquals(1e9f, depth.distance(0f), "no LOD");
        assertEquals(1f, written(m22, m23, NEAR), 1e-5f);
        assertEquals(0.5f, written(m22, m23, FAR), 1e-5f);
        for (float d : new float[] {10f, 100f, 1000f}) {
            assertEquals(d, depth.distance(written(m22, m23, d)), d * 0.01f);
        }
        float[] slot = new float[4];
        depth.write(slot);
        assertEquals(NEAR, slot[0], 0.01f);
        assertEquals(FAR, slot[1], 20f);
        assertEquals(1f, slot[2]);
        assertEquals(1f, slot[3]);
    }
}
