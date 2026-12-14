package com.solarbiscuit.atmosphera.lib.shader;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * GLSL snippets the feature mods insert into the terrain program. Each snippet is compiled in only while its feature
 * is active (wrapped in {@code #ifdef} of the feature macro), so an inactive feature costs nothing on the GPU.
 * Register during mod construction.
 */
public final class ShaderSnippets {
    public static final int PASS_SOLID = 1;
    public static final int PASS_CUTOUT = 2;
    public static final int PASS_TRANSLUCENT = 4;
    public static final int PASS_ALL = PASS_SOLID | PASS_CUTOUT | PASS_TRANSLUCENT;

    public record Snippet(AtmosFeature feature, ShaderHook hook, int passes, int order, String code) {
    }

    private static final List<Snippet> SNIPPETS = new ArrayList<>();
    private static boolean frozen;

    private ShaderSnippets() {
    }

    /**
     * @param passes {@link #PASS_SOLID} | {@link #PASS_CUTOUT} | {@link #PASS_TRANSLUCENT}
     * @param order  lower runs first within a hook
     */
    public static synchronized void register(AtmosFeature feature, ShaderHook hook, int passes, int order, String code) {
        if (frozen) {
            throw new IllegalStateException("Atmosphera shader snippets must be registered during mod construction");
        }
        if (!feature.uses(AtmosFeature.Uses.TERRAIN_SHADER)) {
            throw new IllegalArgumentException(feature.id() + " registers a shader snippet but does not declare Uses.TERRAIN_SHADER");
        }
        SNIPPETS.add(new Snippet(feature, hook, passes, order, code));
    }

    public static synchronized void freeze() {
        frozen = true;
        SNIPPETS.sort(Comparator.comparingInt(Snippet::order));
        ShaderHook[] hooks = ShaderHook.values();
        AtmosFeature[][] table = new AtmosFeature[hooks.length][];
        for (ShaderHook hook : hooks) {
            java.util.Set<AtmosFeature> features = new java.util.LinkedHashSet<>();
            for (Snippet s : SNIPPETS) {
                if (s.hook() == hook) {
                    features.add(s.feature());
                }
            }
            table[hook.ordinal()] = features.toArray(new AtmosFeature[0]);
        }
        byHook = table;
    }

    /**
     * 0.10.3: after {@link #freeze} the snippet list never changes, so {@link #any} reads this table of features per
     * hook without the lock and without allocating (it runs per frame from the LOD bridge).
     */
    private static volatile AtmosFeature[][] byHook;

    /**
     * 0.11.3: {@link #render} per hook after {@link #freeze}. The text depends only on the snippet list (the feature
     * state is in its {@code #if defined} guards), so it never changes once frozen.
     */
    private static String[] rendered;

    /** True once {@link #freeze} ran: the snippet list, and so every {@link #render} result, is final. */
    public static boolean frozen() {
        return byHook != null;
    }

    /** All snippets for a hook, wrapped in their feature and pass guards. */
    public static synchronized String render(ShaderHook hook) {
        if (rendered != null && rendered[hook.ordinal()] != null) {
            return rendered[hook.ordinal()];
        }
        StringBuilder out = new StringBuilder();
        for (Snippet s : SNIPPETS) {
            if (s.hook() != hook) {
                continue;
            }
            out.append("#if defined(").append(s.feature().macro()).append(')');
            if ((s.passes() & PASS_ALL) != PASS_ALL) {
                out.append(" && (0");
                if ((s.passes() & PASS_SOLID) != 0) out.append(" || defined(ATMOS_PASS_SOLID)");
                if ((s.passes() & PASS_CUTOUT) != 0) out.append(" || defined(ATMOS_PASS_CUTOUT)");
                if ((s.passes() & PASS_TRANSLUCENT) != 0) out.append(" || defined(ATMOS_PASS_TRANSLUCENT)");
                out.append(')');
            }
            out.append("\n// ").append(s.feature().id()).append('\n').append(s.code());
            if (!s.code().endsWith("\n")) {
                out.append('\n');
            }
            out.append("#endif\n");
        }
        String text = out.toString();
        if (frozen) {
            if (rendered == null) {
                rendered = new String[ShaderHook.values().length];
            }
            rendered[hook.ordinal()] = text;
        }
        return text;
    }

    public static synchronized int count() {
        return SNIPPETS.size();
    }

    /** Whether any snippet of an active feature (per {@code active}) is registered for the hook. Any thread. */
    public static boolean any(java.util.function.Predicate<AtmosFeature> active, ShaderHook hook) {
        AtmosFeature[][] table = byHook;
        if (table == null) {
            return anyBeforeFreeze(active, hook);
        }
        for (AtmosFeature feature : table[hook.ordinal()]) {
            if (active.test(feature)) {
                return true;
            }
        }
        return false;
    }

    /** {@link #any(java.util.function.Predicate, ShaderHook)} for either of two hooks, without a varargs array. */
    public static boolean any(java.util.function.Predicate<AtmosFeature> active, ShaderHook first, ShaderHook second) {
        return any(active, first) || any(active, second);
    }

    /** Whether any snippet of an active feature (per {@code active}) is registered for one of the hooks. */
    public static boolean any(java.util.function.Predicate<AtmosFeature> active, ShaderHook... hooks) {
        for (ShaderHook hook : hooks) {
            if (any(active, hook)) {
                return true;
            }
        }
        return false;
    }

    private static synchronized boolean anyBeforeFreeze(java.util.function.Predicate<AtmosFeature> active, ShaderHook hook) {
        for (Snippet s : SNIPPETS) {
            if (s.hook() == hook && active.test(s.feature())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Features with a snippet at one of the hooks, whether active or not (snippet order; read-only). 0.14.0 (PF-LIB-9):
     * after {@link #freeze} each hook combination is computed once and kept, without the lock (NeoVoxy asks every frame
     * through {@code animationRefreshHz}, DH twice a frame); before, a new set under the class lock per call.
     */
    public static java.util.Set<AtmosFeature> featuresAt(ShaderHook... hooks) {
        int mask = 0;
        for (ShaderHook hook : hooks) {
            mask |= 1 << hook.ordinal();
        }
        return featuresAt(mask);
    }

    /** {@link #featuresAt(ShaderHook...)} for two hooks, without a varargs array (per-frame callers). */
    public static java.util.Set<AtmosFeature> featuresAt(ShaderHook first, ShaderHook second) {
        return featuresAt(1 << first.ordinal() | 1 << second.ordinal());
    }

    private static java.util.Set<AtmosFeature> featuresAt(int mask) {
        java.util.Set<AtmosFeature>[] cache = featureSets;
        if (cache != null) {
            java.util.Set<AtmosFeature> set = cache[mask];
            if (set != null) {
                return set;
            }
        }
        synchronized (ShaderSnippets.class) {
            java.util.Set<AtmosFeature> out = new java.util.LinkedHashSet<>();
            for (Snippet s : SNIPPETS) {
                if ((mask & 1 << s.hook().ordinal()) != 0) {
                    out.add(s.feature());
                }
            }
            java.util.Set<AtmosFeature> set = java.util.Collections.unmodifiableSet(out);
            if (frozen) {
                if (featureSets == null) {
                    @SuppressWarnings("unchecked")
                    java.util.Set<AtmosFeature>[] made = new java.util.Set[1 << ShaderHook.values().length];
                    featureSets = made;
                }
                // a benign race: another thread may store an equal set for the same mask
                featureSets[mask] = set;
            }
            return set;
        }
    }

    /** 0.14.0: {@link #featuresAt} per hook mask once frozen (the snippet list no longer changes). */
    private static volatile java.util.Set<AtmosFeature>[] featureSets;
}
