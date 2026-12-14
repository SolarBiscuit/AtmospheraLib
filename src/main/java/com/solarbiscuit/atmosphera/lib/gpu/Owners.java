package com.solarbiscuit.atmosphera.lib.gpu;

/**
 * Which family mod a resource or a measured section belongs to (0.16.0), as a small index for {@link NativeMemory},
 * {@link GpuResources} and {@link PerfCounters}. {@link #PACK} is everything that is not the family: vanilla, the
 * terrain renderer, LOD mods.
 */
final class Owners {
    private static final String ROOT = "com.solarbiscuit.atmosphera.";
    private static final String GPU = ROOT + "lib.gpu.";
    static final String[] NAMES = {"lib", "lumis", "gale", "torrente", "atmosphera", "stratos", "pack"};
    static final int LIB = 0;
    static final int PACK = NAMES.length - 1;
    static final int COUNT = NAMES.length;

    private static final StackWalker WALKER = StackWalker.getInstance();

    private Owners() {
    }

    /**
     * The innermost family frame outside this package: the code that asked for the resource, whether it called a helper
     * here ({@link Textures}, {@link RenderTargets}) or allocated directly. Walks the stack, so only for creating things.
     */
    static StackWalker.StackFrame caller() {
        return WALKER.walk(frames -> frames
                .filter(f -> f.getClassName().startsWith(ROOT) && !f.getClassName().startsWith(GPU))
                .findFirst()).orElse(null);
    }

    /** The mod of a {@link #caller} frame; the lib when there is none. */
    static int of(StackWalker.StackFrame frame) {
        return frame == null ? LIB : ofClass(frame.getClassName());
    }

    static int ofClass(String className) {
        if (className.startsWith(ROOT)) {
            int end = className.indexOf('.', ROOT.length());
            String mod = end < 0 ? "" : className.substring(ROOT.length(), end);
            for (int i = 0; i < PACK; i++) {
                if (NAMES[i].equals(mod)) {
                    return i;
                }
            }
        }
        return LIB;
    }

    /** The mod of a timer section, by its name: "lumis_shafts_march", "terrain_solid" (the pack's), "scene_depth_copy". */
    static int ofSection(String section) {
        for (int i = 1; i < PACK; i++) {
            if (section.startsWith(NAMES[i] + "_")) {
                return i;
            }
        }
        return section.startsWith("terrain_") || section.startsWith("lod_") || section.startsWith("dh_lod_") ? PACK : LIB;
    }
}
