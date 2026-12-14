package com.solarbiscuit.atmosphera.lib.gpu;

/**
 * Scratch arrays for uniform uploads on the render thread (0.14.0, PF-X-4). LWJGL's {@code float[]} overloads
 * ({@code glUniformMatrix4fv(int, boolean, float[])}, {@code glUniform4fv(int, float[])}) pass the array straight to
 * the driver; {@code MemoryStack.mallocFloat}/{@code floats} create a {@code FloatBuffer} wrapper object every call
 * (about 25 a frame across the family, seen in the audit JFR). Render thread only; fill and upload in one go, as the
 * next caller overwrites the contents.
 */
public final class GlScratch {
    private static final float[] MAT4 = new float[16];

    private GlScratch() {
    }

    /** {@code m} as 16 floats (column-major, as {@code glUniformMatrix4fv} takes them without transposing). */
    public static float[] mat4(org.joml.Matrix4fc m) {
        return m.get(MAT4);
    }
}
