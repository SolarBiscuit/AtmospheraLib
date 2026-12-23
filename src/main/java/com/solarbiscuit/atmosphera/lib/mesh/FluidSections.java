package com.solarbiscuit.atmosphera.lib.mesh;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * 0.17.4 (T-16, PF-X-1): which chunk sections hold fluid quads a fluid hook marked (Torrente's water). Written when a
 * section's mesh is built ({@code MeshingTaskMixin}, chunk-builder threads), read once a frame at the start of the
 * translucent pass, where the lib skips the scene copies when no marked section is in the frame's culled draw list
 * ({@link com.solarbiscuit.atmosphera.lib.gpu.SceneTextures#fluidOnly}). One 256-bit mask per render region (8 x 4 x 8
 * sections), indexed like Xenon's own section index. A section counts from the build that wrote its marked quads, a
 * frame or two before its new mesh is drawn; the copy check is therefore conservative when water appears and may miss
 * one frame where the last water quad of a section was just removed.
 */
public final class FluidSections {
    private static final Long2ObjectOpenHashMap<long[]> REGIONS = new Long2ObjectOpenHashMap<>();
    private static final ThreadLocal<Build> BUILD = ThreadLocal.withInitial(Build::new);
    /** 0.19.2 (CN-LIB-3): counts the levels left; a build that began before the last one is not recorded. */
    private static volatile int levels;
    private static int marked;
    /** True once a section build was seen: before that (or if the mixin did not apply) nothing is known. */
    private static volatile boolean tracking;
    /** 0.17.5: the last frame whose culled draw list held a marked section (render thread). */
    private static long seenFrame = -1;

    private FluidSections() {
    }

    /** The section build running on a thread. */
    private static final class Build {
        boolean wrote;
        int level;
    }

    /** A section build starts on this thread. */
    public static void begin() {
        Build build = BUILD.get();
        build.wrote = false;
        build.level = levels;
        tracking = true;
    }

    /** Whether builds are being recorded at all. */
    public static boolean tracking() {
        return tracking;
    }

    /** This thread wrote a fluid quad with hook bits. */
    public static void mark() {
        BUILD.get().wrote = true;
    }

    /** The build of section {@code index} of region {@code regionKey} finished (not canceled). */
    public static void end(long regionKey, int index) {
        Build build = BUILD.get();
        boolean water = build.wrote;
        long bit = 1L << (index & 63);
        int word = (index >> 6) & 3;
        synchronized (REGIONS) {
            if (build.level != levels) {
                return; // a section of the level left behind
            }
            // 0.18.0 (MIXOPT-012): an array handed out is never written again; a change (rare: a section's first water, or
            // its last) puts a new one in its place
            long[] old = REGIONS.get(regionKey);
            if (water == (old != null && (old[word] & bit) != 0)) {
                return;
            }
            long[] bits = old == null ? new long[4] : old.clone();
            bits[word] ^= bit;
            marked += water ? 1 : -1;
            if ((bits[0] | bits[1] | bits[2] | bits[3]) == 0) {
                REGIONS.remove(regionKey);
            } else {
                REGIONS.put(regionKey, bits);
            }
        }
    }

    /** The marked sections of a region (do not write to it), or null. */
    public static long[] region(long regionKey) {
        synchronized (REGIONS) {
            return REGIONS.get(regionKey);
        }
    }

    public static boolean has(long[] bits, int index) {
        return (bits[(index >> 6) & 3] & (1L << (index & 63))) != 0;
    }

    /** Leaving a level: every section is rebuilt in the next one. */
    public static void clear() {
        synchronized (REGIONS) {
            REGIONS.clear();
            marked = 0;
            levels++;
        }
        seenFrame = -1;
    }

    /**
     * 0.19.2 (CN-LIB-3): forgets regions far from the camera (chunk coordinates), which a long flight piled up. A section
     * whose chunk is still loaded keeps its mesh and is not built again on the way back, so its mark must stay: the
     * distance is twice the farthest a client keeps chunks ({@code renderDistance}, or a server's 32) and a margin.
     */
    public static void prune(int chunkX, int chunkZ, int renderDistance) {
        int keep = 2 * Math.max(32, renderDistance) + 16;
        synchronized (REGIONS) {
            var regions = REGIONS.long2ObjectEntrySet().fastIterator();
            while (regions.hasNext()) {
                var region = regions.next();
                long key = region.getLongKey();
                if (Math.abs(net.minecraft.core.SectionPos.x(key) - chunkX) <= keep
                        && Math.abs(net.minecraft.core.SectionPos.z(key) - chunkZ) <= keep) {
                    continue;
                }
                for (long word : region.getValue()) {
                    marked -= Long.bitCount(word);
                }
                regions.remove();
            }
        }
    }

    /** How many regions hold marked water (for tests and the status line). */
    public static int regions() {
        synchronized (REGIONS) {
            return REGIONS.size();
        }
    }

    /** The translucent pass of {@code frame} found a marked section in its draw list (or nothing is tracked). */
    public static void seen(long frame) {
        seenFrame = frame;
    }

    /**
     * Whether marked water was on screen in this frame or the last (render thread). Passes drawn before terrain (the
     * sky stage) only know the last frame's answer; use it only for work with a fallback in the frame it is skipped.
     */
    public static boolean seenRecently(long frame) {
        return seenFrame >= 0 && frame - seenFrame <= 1;
    }

    public static int marked() {
        synchronized (REGIONS) {
            return marked;
        }
    }
}
