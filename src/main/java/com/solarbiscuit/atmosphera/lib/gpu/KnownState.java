package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.util.Arrays;

/**
 * The bound vertex array and the stencil test, without asking the driver (0.24.5). Neither is in {@code GlStateManager}'s cache, and a driver
 * with a GL thread of its own (Mesa) answers them only after that thread has done everything queued: 14 to 25 microseconds for the first
 * such question of every {@link GlStateSnapshot}, where the program and the framebuffers cost 0.1.
 * <p>
 * So they are predicted: the vertex array is the one {@code GlStateManager} bound last (or the one a snapshot put back), and the stencil test is
 * off. A prediction counts only for a place (the stage a pass runs in) where it was right {@link #CHECK} times in a row. Then one snapshot in
 * {@link #SPOT_EVERY} still asks, and a place that is ever wrong asks the driver for the rest of the session. Inside one run of a stage, what
 * the first pass read and put back is known to the next one as long as nobody bound another vertex array. Render thread only.
 */
public final class KnownState {
    static final int CHECK = 300;
    /** Prime, so that in time it hits every pass of a frame. */
    static final int SPOT_EVERY = 61;
    private static final String[] PLACES = new String[PostPasses.Stage.values().length + 1];
    private static final int[] right = new int[PLACES.length];
    private static final int WRONG = -1;
    /** What {@code GlStateManager} bound last; -1 before the first time. */
    private static int vertexArray = -1;
    private static int binds;
    private static int place;
    private static int snapshots;
    /** Read in this run of the stage, and how many binds there had been. */
    private static boolean read;
    private static int readArray;
    private static boolean readStencil;
    private static int readBinds;
    /** For comparisons in one launch (test op {@code state_reads}): ask the driver as before 0.24.5. */
    public static boolean askDriver;

    static {
        PLACES[0] = "outside the stages";
        for (PostPasses.Stage stage : PostPasses.Stage.values()) {
            PLACES[stage.ordinal() + 1] = stage.name();
        }
    }

    private KnownState() {
    }

    /** From {@code GlStateManager._glBindVertexArray}. */
    public static void bound(int array) {
        vertexArray = array;
        binds++;
    }

    /** From {@code GlStateManager._glDeleteVertexArrays}: a bound array that is deleted leaves 0 bound. */
    public static void deleted(int array) {
        if (vertexArray == array) {
            bound(0);
        }
    }

    /** A snapshot bound this array again, past {@code GlStateManager}. */
    static void restored(int array) {
        vertexArray = array;
    }

    /** A stage begins, or ends (null). */
    static void stage(PostPasses.Stage stage) {
        place = stage == null ? 0 : stage.ordinal() + 1;
        read = false;
    }

    /** Whether {@link #vertexArray} and {@link #stencil} are to be believed for the snapshot that is being taken. */
    static boolean known() {
        if (askDriver) {
            return false;
        }
        if (read && readBinds == binds) {
            return true;
        }
        read = false;
        return right[place] >= CHECK && ++snapshots % SPOT_EVERY != 0;
    }

    static int vertexArray() {
        return read ? readArray : vertexArray;
    }

    static boolean stencil() {
        return read && readStencil;
    }

    /** What the driver said, for a snapshot that asked. */
    static void answered(int array, boolean stencil) {
        if (right[place] != WRONG && !askDriver) {
            if (array == vertexArray && !stencil) {
                right[place]++;
            } else {
                if (right[place] >= CHECK) {
                    AtmospheraLib.LOGGER.warn("The vertex array or stencil test at {} was not as predicted; asking the driver there from now on.",
                            PLACES[place]);
                }
                right[place] = WRONG;
            }
        }
        read = place != 0;
        readArray = array;
        readStencil = stencil;
        readBinds = binds;
    }

    /** "vertex array and stencil known at: ..." for the status. */
    public static String describe() {
        StringBuilder known = new StringBuilder();
        StringBuilder asked = new StringBuilder();
        for (int i = 0; i < PLACES.length; i++) {
            if (right[i] != 0) {
                StringBuilder to = right[i] >= CHECK ? known : asked;
                to.append(to.isEmpty() ? "" : ", ").append(PLACES[i]);
                if (right[i] > 0 && right[i] < CHECK) {
                    to.append(" (").append(right[i]).append('/').append(CHECK).append(')');
                }
            }
        }
        return "vertex array and stencil known at: " + (known.isEmpty() ? "nowhere" : known) + "; asked at: " + (asked.isEmpty() ? "nowhere" : asked)
                + (askDriver ? " (switched off)" : "");
    }

    /** For tests. */
    static void reset() {
        Arrays.fill(right, 0);
        vertexArray = -1;
        snapshots = 0;
        askDriver = false;
        stage(null);
    }
}
