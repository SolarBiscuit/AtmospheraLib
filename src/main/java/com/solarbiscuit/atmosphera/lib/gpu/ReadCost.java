package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.DevFlags;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * 0.24.5, developers only ({@code -Datmospheralib.readCost=true}, or {@code read_cost=true} in
 * atmospheralib-dev.properties): what each state read of
 * {@link GlStateSnapshot} that vanilla does not cache costs on this driver. A threaded driver answers some from its own
 * copy and waits for its GL thread at others; then the first such read pays for the whole queue. So the order turns with every
 * snapshot, and a read that is cheap in every place never waits. One log line every {@link #EVERY} snapshots. Render thread.
 */
final class ReadCost {
    static final boolean ON = Boolean.getBoolean("atmospheralib.readCost") || Boolean.parseBoolean(DevFlags.text("read_cost", "false"));
    private static final int EVERY = 6000;
    private static final String[] NAMES = {"draw framebuffer", "read framebuffer", "program", "vertex array", "scissor box", "stencil"};
    private static final int[] BOX = new int[4];
    private static final long[] first = new long[NAMES.length];
    private static final long[] later = new long[NAMES.length];
    private static final int[] firsts = new int[NAMES.length];
    private static final int[] laters = new int[NAMES.length];
    private static int snapshots;

    private ReadCost() {
    }

    /** Before a snapshot reads for real: its own reads then find the driver's queue empty. */
    static void measure() {
        int start = snapshots % NAMES.length;
        for (int i = 0; i < NAMES.length; i++) {
            int which = (start + i) % NAMES.length;
            long t = System.nanoTime();
            read(which);
            t = System.nanoTime() - t;
            if (i == 0) {
                first[which] += t;
                firsts[which]++;
            } else {
                later[which] += t;
                laters[which]++;
            }
        }
        if (++snapshots % EVERY == 0) {
            StringBuilder line = new StringBuilder("State read cost in microseconds, as first read of a snapshot / after another:");
            for (int i = 0; i < NAMES.length; i++) {
                line.append(String.format(java.util.Locale.ROOT, " %s %.2f / %.2f;", NAMES[i], first[i] / 1000.0 / Math.max(1, firsts[i]),
                        later[i] / 1000.0 / Math.max(1, laters[i])));
                first[i] = later[i] = 0;
                firsts[i] = laters[i] = 0;
            }
            AtmospheraLib.LOGGER.info(line.toString());
        }
    }

    private static void read(int which) {
        switch (which) {
            case 0 -> GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
            case 1 -> GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
            case 2 -> GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
            case 3 -> GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
            case 4 -> GL11C.glGetIntegerv(GL11C.GL_SCISSOR_BOX, BOX);
            default -> GL11C.glIsEnabled(GL11C.GL_STENCIL_TEST);
        }
    }
}
