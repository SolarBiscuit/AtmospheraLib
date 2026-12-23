package com.solarbiscuit.atmosphera.lib.gpu;

import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The family's off-heap memory, per mod (0.16.0): the same calls as LWJGL's {@link MemoryUtil}, with each block recorded
 * until it is freed. Java's garbage collector never frees this memory, so a block whose owner forgets it is lost until
 * the game ends; {@link MemoryReport} shows such blocks after a world is left and when the game closes.
 * <p>
 * Any thread. The record costs a map entry per block, so use it for buffers that live longer than a call; short-lived
 * ones belong on a {@code MemoryStack}. A buffer must be freed here with the instance (or any view starting at the same
 * address) it was allocated as.
 */
public final class NativeMemory {
    private record Block(int mod, long bytes, String site) {
    }

    private static final Map<Long, Block> LIVE = new ConcurrentHashMap<>();
    private static final long[] BYTES = new long[Owners.COUNT];
    private static final long[] PEAK = new long[Owners.COUNT];
    private static final int[] BLOCKS = new int[Owners.COUNT];
    private static final long[] TOTAL = new long[Owners.COUNT];
    private static final Object LOCK = new Object();

    private NativeMemory() {
    }

    public static ByteBuffer alloc(int bytes) {
        return track(MemoryUtil.memAlloc(bytes));
    }

    /** Zeroed memory. */
    public static ByteBuffer calloc(int bytes) {
        return track(MemoryUtil.memCalloc(bytes));
    }

    public static FloatBuffer allocFloat(int floats) {
        FloatBuffer buffer = MemoryUtil.memAllocFloat(floats);
        add(MemoryUtil.memAddress0(buffer), floats * 4L);
        return buffer;
    }

    public static ShortBuffer allocShort(int shorts) {
        ShortBuffer buffer = MemoryUtil.memAllocShort(shorts);
        add(MemoryUtil.memAddress0(buffer), shorts * 2L);
        return buffer;
    }

    public static void free(ByteBuffer buffer) {
        if (buffer != null && known(MemoryUtil.memAddress0(buffer))) {
            MemoryUtil.memFree(buffer);
        }
    }

    public static void free(FloatBuffer buffer) {
        if (buffer != null && known(MemoryUtil.memAddress0(buffer))) {
            MemoryUtil.memFree(buffer);
        }
    }

    public static void free(ShortBuffer buffer) {
        if (buffer != null && known(MemoryUtil.memAddress0(buffer))) {
            MemoryUtil.memFree(buffer);
        }
    }

    /**
     * Records memory allocated by someone else (stb_image's pixels, a direct buffer kept for the whole game) and returns
     * the buffer. Call {@link #forget} right before it is released.
     */
    public static <T extends java.nio.Buffer> T adopt(T buffer, long bytes) {
        if (buffer == null) {
            return null;
        }
        add(MemoryUtil.memAddress0(buffer), bytes);
        return buffer;
    }

    /** The counterpart of {@link #adopt}: the memory is about to be released by its own allocator. */
    public static void forget(java.nio.Buffer buffer) {
        if (buffer != null) {
            remove(MemoryUtil.memAddress0(buffer));
        }
    }

    /**
     * 0.18.0 (GPU-026): takes a block off the record before it is freed. One that is not on it was freed already (freeing it
     * again ends the game inside the allocator) or never came from here: it is left alone and reported.
     */
    private static boolean known(long address) {
        if (remove(address)) {
            return true;
        }
        if (REPORTED.compareAndSet(false, true)) {
            com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.error("Native memory freed twice, or not allocated through "
                    + "NativeMemory; left alone", new Throwable("caller"));
        }
        return false;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean REPORTED = new java.util.concurrent.atomic.AtomicBoolean();

    static long bytes(int mod) {
        synchronized (LOCK) {
            return BYTES[mod];
        }
    }

    static long peak(int mod) {
        synchronized (LOCK) {
            return PEAK[mod];
        }
    }

    static int blocks(int mod) {
        synchronized (LOCK) {
            return BLOCKS[mod];
        }
    }

    /** Everything allocated since the game started, freed or not: a fast-growing number means churn. */
    static long total(int mod) {
        synchronized (LOCK) {
            return TOTAL[mod];
        }
    }

    /** Live blocks by the code that allocated them: "FieldCompose.java:412 x1 256 KB". */
    static Map<String, long[]> bySite() {
        Map<String, long[]> sites = new LinkedHashMap<>();
        for (Block block : LIVE.values()) {
            long[] acc = sites.computeIfAbsent(block.site(), s -> new long[2]);
            acc[0]++;
            acc[1] += block.bytes();
        }
        return sites;
    }

    private static ByteBuffer track(ByteBuffer buffer) {
        add(MemoryUtil.memAddress0(buffer), buffer.capacity());
        return buffer;
    }

    private static void add(long address, long bytes) {
        StackWalker.StackFrame caller = Owners.caller();
        int mod = Owners.of(caller);
        String site = caller == null ? "?" : caller.getFileName() + ":" + caller.getLineNumber();
        synchronized (LOCK) { // 0.18.0 (GPU-009): the map inside too, or a free between the two left the sums wrong
            Block old = LIVE.put(address, new Block(mod, bytes, site));
            if (old != null) {
                // the address was released behind our back (memFree without NativeMemory) and handed out again
                BYTES[old.mod()] -= old.bytes();
                BLOCKS[old.mod()]--;
            }
            BYTES[mod] += bytes;
            TOTAL[mod] += bytes;
            BLOCKS[mod]++;
            PEAK[mod] = Math.max(PEAK[mod], BYTES[mod]);
        }
    }

    private static boolean remove(long address) {
        synchronized (LOCK) {
            Block block = LIVE.remove(address);
            if (block == null) {
                return false;
            }
            BYTES[block.mod()] -= block.bytes();
            BLOCKS[block.mod()]--;
            return true;
        }
    }
}
