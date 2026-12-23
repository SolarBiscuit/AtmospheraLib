package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Off-heap and video memory per mod, and the leak check (0.16.0).
 * <ul>
 *   <li><b>Leaving a world</b> ({@link #worldLeft}): what each mod still holds, compared with the last time the same
 *       dimension was left. Buffers kept for reuse are normal, so the amount itself is no fault; growing again and again
 *       is. Two growing visits in a row log a warning that names the code or the owner labels that grew. 0.18.0: growing
 *       means more blocks or objects, or the same number holding at least {@value #GROWN_BYTES} bytes more. What no family code
 *       asked for by name counts as the library's.</li>
 *   <li><b>Closing the game</b> ({@link #shutdown}): the handles and blocks no owner freed before the library swept
 *       them.</li>
 * </ul>
 * With {@code general.perf_counters} on, every event and one row per mod each 10 s go to
 * {@code logs/atmospheralib-memory.csv}. Without it only a suspected leak is logged. Render thread.
 */
public final class MemoryReport {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String HEADER = "time,event,mod,native_live,native_peak,native_count,native_total,gl_bytes,gl_peak,"
            + "gl_handles,native_grown,gl_grown,native_grown_b,gl_grown_b\n";
    private static final long GROWN_BYTES = 1L << 20;

    /** What one dimension's last visit left behind. */
    private static final class Visit {
        private final int[] blocks = new int[Owners.COUNT];
        private final int[] handles = new int[Owners.COUNT];
        private final long[] nativeBytes = new long[Owners.COUNT];
        private final long[] glBytes = new long[Owners.COUNT];
        private final boolean[] grew = new boolean[Owners.COUNT];
        private Map<String, Integer> owners = Map.of();
        private Map<String, long[]> sites = Map.of();
    }

    private static final Map<String, Visit> VISITS = new HashMap<>();
    private static String lastLeak = "none seen";

    private MemoryReport() {
    }

    /** After the features let go of the level of {@code dimension}. */
    public static void worldLeft(String dimension) {
        Visit before = VISITS.get(dimension);
        Visit now = new Visit();
        now.owners = GpuResources.byOwner();
        now.sites = NativeMemory.bySite();
        StringBuilder rows = new StringBuilder();
        String time = LocalDateTime.now().format(TIME);
        for (int mod = 0; mod < Owners.PACK; mod++) {
            now.blocks[mod] = NativeMemory.blocks(mod);
            now.handles[mod] = GpuResources.handles(mod);
            int blocks = before == null ? 0 : now.blocks[mod] - before.blocks[mod];
            int handles = before == null ? 0 : now.handles[mod] - before.handles[mod];
            now.nativeBytes[mod] = NativeMemory.bytes(mod);
            now.glBytes[mod] = GpuResources.bytes(mod);
            long nativeMore = before == null ? 0 : now.nativeBytes[mod] - before.nativeBytes[mod];
            long glMore = before == null ? 0 : now.glBytes[mod] - before.glBytes[mod];
            now.grew[mod] = grown(blocks, handles, nativeMore, glMore);
            row(rows, time, "unload", mod, blocks, handles, nativeMore, glMore);
            if (now.grew[mod] && before != null && before.grew[mod]) {
                lastLeak = String.format(Locale.ROOT, "%s in %s: %+d native blocks (%+.1f MB), %+d GL objects (%+.1f MB)"
                        + " (%s)", Owners.NAMES[mod], dimension, blocks, nativeMore / 1048576.0, handles, glMore / 1048576.0,
                        growth(before, now));
                AtmospheraLib.LOGGER.warn("Possible leak, twice in a row: {}", lastLeak);
            }
        }
        VISITS.put(dimension, now);
        write(rows);
    }

    /** Whether a mod holds more than after its last visit: more things, or much more in as many. */
    static boolean grown(int blocks, int handles, long nativeBytes, long glBytes) {
        return blocks > 0 || handles > 0 || nativeBytes >= GROWN_BYTES || glBytes >= GROWN_BYTES;
    }

    /** Before the library frees what is left. */
    public static void shutdown() {
        StringBuilder rows = new StringBuilder();
        String time = LocalDateTime.now().format(TIME);
        int handles = 0;
        int blocks = 0;
        for (int mod = 0; mod < Owners.PACK; mod++) {
            row(rows, time, "shutdown", mod, 0, 0, 0, 0);
            handles += GpuResources.handles(mod);
            blocks += NativeMemory.blocks(mod);
        }
        if (PerfCounters.enabled) {
            AtmospheraLib.LOGGER.info("At shutdown: {} GL objects and {} native blocks not freed by their owners. GL: {}. Native: {}",
                    handles, blocks, GpuResources.byOwner(), describe(NativeMemory.bySite()));
            // The writer thread is a daemon and may not run any more.
            append(rows.toString());
        }
    }

    /** Every 10 s from {@link PerfCounters}. */
    static void window(String time) {
        StringBuilder rows = new StringBuilder();
        for (int mod = 0; mod < Owners.PACK; mod++) {
            row(rows, time, "window", mod, 0, 0, 0, 0);
        }
        write(rows);
    }

    /** For the status: "Off-heap: lumis 1.2 MB in 5 (peak 1.4) ... | leaks: none seen". */
    public static String describe() {
        StringBuilder b = new StringBuilder("Off-heap memory:");
        for (int mod = 0; mod < Owners.PACK; mod++) {
            if (NativeMemory.peak(mod) > 0) {
                b.append(String.format(Locale.ROOT, " %s %.2f MB in %d (peak %.2f)", Owners.NAMES[mod],
                        NativeMemory.bytes(mod) / 1048576.0, NativeMemory.blocks(mod), NativeMemory.peak(mod) / 1048576.0));
            }
        }
        return b.append(" | leaks: ").append(lastLeak).toString();
    }

    private static void row(StringBuilder rows, String time, String event, int mod, int blocks, int handles, long nativeMore,
                            long glMore) {
        rows.append(time).append(',').append(event).append(',').append(Owners.NAMES[mod]).append(',')
                .append(NativeMemory.bytes(mod)).append(',').append(NativeMemory.peak(mod)).append(',')
                .append(NativeMemory.blocks(mod)).append(',').append(NativeMemory.total(mod)).append(',')
                .append(GpuResources.bytes(mod)).append(',').append(GpuResources.peakBytes(mod)).append(',')
                .append(GpuResources.handles(mod)).append(',').append(blocks).append(',').append(handles).append(',').append(nativeMore)
                .append(',').append(glMore).append('\n');
    }

    private static String growth(Visit before, Visit now) {
        StringBuilder b = new StringBuilder();
        now.owners.forEach((owner, n) -> {
            int more = n - before.owners.getOrDefault(owner, 0);
            if (more > 0) {
                b.append(b.isEmpty() ? "" : ", ").append(owner).append(" +").append(more);
            }
        });
        now.sites.forEach((site, acc) -> {
            long more = acc[0] - before.sites.getOrDefault(site, new long[2])[0];
            if (more > 0) {
                b.append(b.isEmpty() ? "" : ", ").append(site).append(" +").append(more);
            }
        });
        return b.toString();
    }

    private static String describe(Map<String, long[]> sites) {
        StringBuilder b = new StringBuilder();
        sites.forEach((site, acc) -> b.append(b.isEmpty() ? "" : ", ").append(site).append(" x").append(acc[0]).append(' ')
                .append(acc[1] / 1024).append(" KB"));
        return b.isEmpty() ? "none" : b.toString();
    }

    private static void write(StringBuilder rows) {
        if (PerfCounters.enabled) {
            String text = rows.toString();
            PerfCounters.WRITER.execute(() -> append(text));
        }
    }

    private static synchronized void append(String rows) {
        try {
            Path file = FMLPaths.GAMEDIR.get().resolve("logs").resolve("atmospheralib-memory.csv");
            if (!Files.exists(file)) {
                Files.writeString(file, HEADER);
            }
            Files.writeString(file, rows, StandardOpenOption.APPEND);
        } catch (IOException e) {
            AtmospheraLib.LOGGER.debug("Could not write the memory CSV: {}", e.toString());
        }
    }
}
