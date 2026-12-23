package com.solarbiscuit.atmosphera.lib.gpu;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Locale;

/**
 * 0.18.0: what else took time while the counters measured: garbage collection, heap in use, and the processor load of the
 * whole computer and of the game. One row each 10 s in {@code logs/atmospheralib-jvm.csv}
 * ({@code time,window_s,gc_ms,gc_count,heap_mb,cpu_all,cpu_game}; loads in percent, -1 when the JVM does not say). A run
 * whose neighbors differ here (a collection, another program) is noisy, whatever the mod did. Render thread.
 */
final class JvmStats {
    static final String FILE = "atmospheralib-jvm.csv";
    static final String HEADER = "time,window_s,gc_ms,gc_count,heap_mb,cpu_all,cpu_game\n";
    private static long gcMillis;
    private static long gcCount;

    private JvmStats() {
    }

    /** The window begins. */
    static void start() {
        gcMillis = gc(true);
        gcCount = gc(false);
        load(true); // the first answer covers the time since the last question
        load(false);
    }

    /** The window of {@code seconds} ends: its row. */
    static void window(String time, double seconds) {
        long millis = gc(true);
        long count = gc(false);
        Runtime runtime = Runtime.getRuntime();
        PerfCounters.log(FILE, HEADER, row(time, seconds, millis - gcMillis, count - gcCount,
                (runtime.totalMemory() - runtime.freeMemory()) >> 20, load(true), load(false)));
        gcMillis = millis;
        gcCount = count;
    }

    static String row(String time, double seconds, long millis, long count, long heapMb, double all, double game) {
        return String.format(Locale.ROOT, "%s,%.1f,%d,%d,%d,%.1f,%.1f\n", time, seconds, millis, count, heapMb, all, game);
    }

    private static long gc(boolean time) {
        long sum = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            sum += Math.max(0, time ? bean.getCollectionTime() : bean.getCollectionCount());
        }
        return sum;
    }

    private static double load(boolean all) {
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
                double load = all ? os.getCpuLoad() : os.getProcessCpuLoad();
                return load >= 0 ? load * 100.0 : -1;
            }
        } catch (LinkageError notThisJvm) {
            // only the JDKs built on OpenJDK have it
        }
        return -1;
    }
}
