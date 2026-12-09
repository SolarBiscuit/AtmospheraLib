package com.solarbiscuit.atmosphera.lib.world;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.net.CloudFieldNet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The synoptic cloud field's data contract (0.11.9; {@code docs/roadmap/STRATOS-SYNOPTIC-FIELD.md}). A weather mod
 * (Stratos) simulates a coarse 2D field of slow cloud quantities on the server and sends each player a window of it as
 * a {@link Snapshot} every few seconds; a sky mod (Atmosphera) renders the clouds from the two latest snapshots. The
 * library only carries the data: nothing here simulates or renders.
 * <p>
 * Common code (loads on a dedicated server). The client state is written on the main thread and read anywhere;
 * {@link #view()} returns one consistent pair. Readers must check {@link Snapshot#dimension()} against their level: a
 * snapshot sent just before a dimension change can arrive after it.
 */
public final class CloudField {
    /** The snapshot layout version this library writes and reads. */
    public static final int FORMAT = 1;
    /** Largest window side accepted from the network, in cells. */
    public static final int MAX_SIZE = 96;
    /** Bytes per cell: two groups of four channels. */
    public static final int CHANNELS = 8;

    /** Channel indices for {@link Snapshot#channel}: group A (q h s a), then group B (u v d c). */
    public static final int Q = 0, H = 1, S = 2, A = 3, U = 4, V = 5, D = 6, C = 7;

    /**
     * One window of the field.
     *
     * @param dimension   the level it belongs to
     * @param simTick     the field's sim clock (game ticks plus the skip offset) when it was taken
     * @param originCellX world cell coordinate of the window's first column ({@code x = originCellX * cellSize}),
     *                    in the field's drift frame (see {@code lowX})
     * @param originCellZ the same along z
     * @param cellSize    blocks per cell (128)
     * @param size        cells per side
     * @param data        {@code size² × 8} bytes in two interleaved groups: {@code [0, 4n)} = q h s a per cell,
     *                    {@code [4n, 8n)} = u v d c per cell (n = size², row-major, x fastest). Uploads as two RGBA8
     *                    textures as it is. q cloud water, h vertical development, s stratiform fraction, a age, c
     *                    instability: 0..1 as 0..255. u, v residual wind: signed, 128 = 0, 0.25 blocks a second per
     *                    step; d divergence: signed, 128 = 0. Never modified after the snapshot is made.
     * @param lowX        the low deck's drift integral (blocks); the renderer's cloud offset. The field's frame moves
     *                    with it, so every player's clouds line up.
     * @param lowZ        the same along z
     * @param highX       the high deck's drift integral
     * @param highZ       the same along z
     * @param evoX        the shape noise's own drift
     * @param evoZ        the same along z
     * @param jump        the field jumped (a skip of day time, a re-seed): crossfade instead of interpolating
     */
    public record Snapshot(ResourceKey<Level> dimension, long simTick, int originCellX, int originCellZ, int cellSize,
                           int size, byte[] data, double lowX, double lowZ, double highX, double highZ, double evoX,
                           double evoZ, boolean jump) {
        public Snapshot {
            if (dimension == null || data == null) {
                throw new IllegalArgumentException("cloud field snapshot without a dimension or data");
            }
            if (size < 1 || size > MAX_SIZE || cellSize < 1 || data.length != size * size * CHANNELS) {
                throw new IllegalArgumentException("cloud field snapshot: size " + size + ", cell " + cellSize
                        + ", " + data.length + " bytes");
            }
        }

        public int cells() {
            return size * size;
        }

        /** One channel of one cell (cell = x + z * size), 0-255. */
        public int channel(int channel, int cell) {
            int group = channel >> 2;
            return data[group * 4 * cells() + cell * 4 + (channel & 3)] & 0xFF;
        }
    }

    /**
     * What the client renders: the latest snapshot, the one before it (null after a reset), and when the latest
     * arrived ({@link System#nanoTime()}), for the crossfade.
     */
    public record View(Snapshot latest, Snapshot previous, long receivedNanos) {
    }

    private static volatile View network;
    private static volatile View local;
    private static volatile boolean useLocal;
    private static final List<Consumer<Snapshot>> LISTENERS = new CopyOnWriteArrayList<>();

    private CloudField() {
    }

    // ---- client ----

    /** The field to render now, or null. While local mode is on ({@link #useLocal}) the local field wins. */
    public static View view() {
        return useLocal ? local : network;
    }

    /** Whether a field is there to render (in any dimension; check the snapshot's). */
    public static boolean present() {
        return view() != null;
    }

    /** Client: a snapshot arrived from the server. Main thread (the network handler queues it there). */
    public static void accept(Snapshot snapshot) {
        View next = advance(network, snapshot);
        if (next != null) {
            network = next;
            if (!useLocal) {
                notify(snapshot);
            }
        }
    }

    /**
     * Client: local mode, for a field computed on the client itself (Stratos's {@code field_local} dev path, later
     * its timelapse view). While on, {@link #view()} returns the local field and server snapshots are kept but not
     * shown; turning it off shows the server's field again at once. Main thread.
     */
    public static void useLocal(boolean on) {
        if (useLocal == on) {
            return;
        }
        useLocal = on;
        if (!on) {
            local = null;
        }
        View v = view();
        notify(v != null ? v.latest() : null);
    }

    /** Client: a snapshot from the local field. Ignored unless local mode is on. Main thread. */
    public static void acceptLocal(Snapshot snapshot) {
        if (!useLocal) {
            return;
        }
        View next = advance(local, snapshot);
        if (next != null) {
            local = next;
            notify(snapshot);
        }
    }

    /**
     * Client: runs on the main thread after each snapshot that changes {@link #view()}, with that snapshot, or with
     * null when the field went away (leaving a level, local mode off without a server field). Register once.
     */
    public static void addListener(Consumer<Snapshot> listener) {
        LISTENERS.add(listener);
    }

    /** Client: forget the server's field (leaving a level or server). Local mode stays as its owner set it. */
    public static void clearSynced() {
        if (network == null) {
            return;
        }
        network = null;
        if (!useLocal) {
            notify(null);
        }
    }

    private static View advance(View current, Snapshot snapshot) {
        if (current == null || !current.latest().dimension().equals(snapshot.dimension())
                || current.latest().cellSize() != snapshot.cellSize()) {
            return new View(snapshot, null, System.nanoTime());
        }
        if (!snapshot.jump() && snapshot.simTick() < current.latest().simTick()) {
            return null; // out of order
        }
        return new View(snapshot, current.latest(), System.nanoTime());
    }

    private static void notify(Snapshot snapshot) {
        for (Consumer<Snapshot> listener : LISTENERS) {
            try {
                listener.accept(snapshot);
            } catch (RuntimeException e) {
                AtmospheraLib.LOGGER.warn("A cloud field listener failed: {}", e.toString());
            }
        }
    }

    // ---- server ----

    /** Whether this player's client takes cloud field snapshots (it has AtmospheraLib 0.11.9 or newer). */
    public static boolean reaches(ServerPlayer player) {
        return CloudFieldNet.reaches(player);
    }

    /**
     * Sends a snapshot to one player; nothing when {@link #reaches} is false. The payload is filtered and deflated on
     * the calling thread (about 0.3-0.7 ms for a 48² window), so a weather mod may call this from a worker thread.
     */
    public static void send(ServerPlayer player, Snapshot snapshot) {
        CloudFieldNet.send(player, snapshot);
    }
}
