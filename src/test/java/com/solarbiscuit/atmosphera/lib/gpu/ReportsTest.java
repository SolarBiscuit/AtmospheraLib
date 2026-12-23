package com.solarbiscuit.atmosphera.lib.gpu;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the test reports and the upload guard count (0.18.0). */
class ReportsTest {
    @Test
    void aLeakShowsInBytesToo() {
        assertFalse(MemoryReport.grown(0, 0, 4096, 4096), "noise");
        assertTrue(MemoryReport.grown(1, 0, 0, 0));
        assertTrue(MemoryReport.grown(0, 1, 0, 0));
        assertTrue(MemoryReport.grown(0, 0, 8L << 20, 0), "one block that grew");
        assertTrue(MemoryReport.grown(0, 0, 0, 8L << 20), "one texture that grew");
    }

    @Test
    void theJvmRowHasOneValuePerColumn() {
        String row = JvmStats.row("12:00:00", 5.04, 12, 1, 900, 31.26, 12.5);
        assertEquals("12:00:00,5.0,12,1,900,31.3,12.5\n", row);
        assertEquals(JvmStats.HEADER.split(",").length, row.split(",").length);
    }

    @Test
    void packedTexelsAreCountedOnce() {
        assertEquals(4, GlCalls.texelBytes(GL11C.GL_RGBA, GL12C.GL_UNSIGNED_INT_8_8_8_8_REV));
        assertEquals(4, GlCalls.texelBytes(GL11C.GL_RGB, GL30C.GL_UNSIGNED_INT_10F_11F_11F_REV));
        assertEquals(2, GlCalls.texelBytes(GL11C.GL_RGB, GL12C.GL_UNSIGNED_SHORT_5_6_5));
        assertEquals(4, GlCalls.texelBytes(GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE));
        assertEquals(8, GlCalls.texelBytes(GL11C.GL_RGBA, GL30C.GL_HALF_FLOAT));
    }
}
