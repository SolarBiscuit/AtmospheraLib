package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.compat.OverlapGuard;
import com.solarbiscuit.atmosphera.lib.compat.PackProfiles;
import com.solarbiscuit.atmosphera.lib.compat.ShaderPackState;
import com.solarbiscuit.atmosphera.lib.testsupport.FakeGl;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL20C;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Terrain sampler units as the whole family requests them, assigned by the real {@code TerrainSamplers} code against
 * driver limits answered by {@link FakeGl} (no driver). On the smallest limits GL 3.3 allows every sampler gets a unit;
 * with fewer, the lowest priorities lose theirs and their features turn off with "no free texture unit".
 */
class TerrainSamplersTest {
    /** GL 3.3 minimums: combined units, fragment samplers per program, vertex samplers per program. */
    static final int GL33_COMBINED = 48, GL33_FRAGMENT = 16, GL33_VERTEX = 16;
    /** Xenon's own samplers (block atlas in the fragment stage, lightmap in the vertex stage) and the 2 scene copies. */
    static final int XENON_FRAGMENT = 1, XENON_VERTEX = 1, SCENE_COPIES = 2;

    /** A view of one sampler's private state. */
    record View(Object sampler, String name, int unit, String problem, boolean legacy, int priority,
                TerrainSamplers.Stage stage, com.solarbiscuit.atmosphera.lib.feature.AtmosFeature feature) {
    }

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @AfterAll
    static void leaveTheMinimumLayout() throws Exception {
        resolveWith(GL33_COMBINED, GL33_FRAGMENT, GL33_VERTEX);
    }

    @Test
    void familyFitsTheGl33Minimum() throws Exception {
        List<View> all = resolveWith(GL33_COMBINED, GL33_FRAGMENT, GL33_VERTEX);
        assertTrue(all.size() >= 3, "expected the family's samplers, got " + all);
        Set<Integer> units = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (View v : all) {
            assertNull(v.problem(), v.name() + ": " + v.problem());
            assertTrue(v.unit() >= TerrainSamplers.FIRST_UNIT, v.name() + " unit " + v.unit() + " below FIRST_UNIT "
                    + TerrainSamplers.FIRST_UNIT + " (vanilla's 12 tracked units, Xenon's, the scene copies)");
            assertTrue(units.add(v.unit()), "unit " + v.unit() + " given twice: " + TerrainSamplers.describe());
            assertTrue(names.add(v.name()), "sampler name used twice: " + v.name());
        }
        // register(): units 14, 15 in registration order. request(): contiguous from FIRST_REQUESTED.
        List<View> legacy = all.stream().filter(View::legacy).toList();
        for (int i = 0; i < legacy.size(); i++) {
            assertEquals(TerrainSamplers.FIRST_UNIT + i, legacy.get(i).unit(), legacy.get(i).name());
        }
        List<View> requested = byUnit(all.stream().filter(v -> !v.legacy()).toList());
        for (int i = 0; i < requested.size(); i++) {
            assertEquals(TerrainSamplers.FIRST_REQUESTED + i, requested.get(i).unit(), requested.get(i).name());
        }
        int fragment = XENON_FRAGMENT + SCENE_COPIES + (int) all.stream().filter(v -> v.stage() == TerrainSamplers.Stage.FRAGMENT).count();
        int vertex = XENON_VERTEX + (int) all.stream().filter(v -> v.stage() == TerrainSamplers.Stage.VERTEX).count();
        assertTrue(fragment <= GL33_FRAGMENT, fragment + " fragment samplers in one terrain program (GL 3.3: 16)");
        assertTrue(vertex <= GL33_VERTEX, vertex + " vertex samplers in one terrain program (GL 3.3: 16)");
        assertPriorityOrder(requested);
    }

    @Test
    void lowestPriorityLosesWhenTheFragmentStageIsFull() throws Exception {
        List<View> first = resolveWith(GL33_COMBINED, GL33_FRAGMENT, GL33_VERTEX);
        // The lowest-priority fragment request whose feature is on by default: it and everything after it in priority
        // order must lose their unit when the stage has room for exactly the ones before it.
        List<View> order = priorityOrder(first).stream().filter(v -> v.stage() == TerrainSamplers.Stage.FRAGMENT).toList();
        int victim = order.size() - 1;
        while (victim >= 0 && !order.get(victim).feature().isEnabled()) {
            victim--;
        }
        assertTrue(victim >= 0, "no enabled fragment request to overflow: " + order);
        int used = XENON_FRAGMENT + SCENE_COPIES + (int) first.stream()
                .filter(v -> v.stage() == TerrainSamplers.Stage.FRAGMENT).count();
        int lost = order.size() - victim;
        List<View> after = resolveWith(GL33_COMBINED, used - lost, GL33_VERTEX);
        for (int i = 0; i < order.size(); i++) {
            View v = find(after, order.get(i).name());
            if (i < victim) {
                assertTrue(v.unit() >= 0, v.name() + " (priority " + v.priority() + ") should keep its unit");
            } else {
                assertEquals(-1, v.unit(), v.name() + " (priority " + v.priority() + ") should lose its unit");
                assertNotNull(v.problem(), v.name());
                assertTrue(v.problem().startsWith("no free texture unit"), v.problem());
            }
        }
        View lostOne = find(after, order.get(victim).name());
        String problem = TerrainSamplers.unitProblem(lostOne.feature());
        assertNotNull(problem, lostOne.feature().id() + " has no unit problem");
        // OverlapGuard is what AtmosState asks: the feature is off, for this reason.
        String reason = OverlapGuard.reason(lostOne.feature(), environment());
        assertEquals(problem, reason, lostOne.feature().id() + " should be off for the missing unit");
        assertTrue(TerrainSamplers.describe().contains(lostOne.name() + " none"), TerrainSamplers.describe());
    }

    @Test
    void combinedLimitCutsTheLowestPriorityOfAnyStage() throws Exception {
        List<View> requested = priorityOrder(resolveWith(GL33_COMBINED, GL33_FRAGMENT, GL33_VERTEX));
        View last = requested.get(requested.size() - 1);
        List<View> after = resolveWith(TerrainSamplers.FIRST_REQUESTED + requested.size() - 1, GL33_FRAGMENT, GL33_VERTEX);
        assertEquals(-1, find(after, last.name()).unit(), last.name() + " should lose its unit");
        for (View v : requested.subList(0, requested.size() - 1)) {
            assertTrue(find(after, v.name()).unit() >= 0, v.name() + " should keep its unit");
        }
    }

    // ---- helpers ----

    private static void assertPriorityOrder(List<View> requestedByUnit) {
        for (int i = 1; i < requestedByUnit.size(); i++) {
            View a = requestedByUnit.get(i - 1), b = requestedByUnit.get(i);
            assertTrue(a.priority() >= b.priority(), a.name() + " (priority " + a.priority() + ", unit " + a.unit()
                    + ") before " + b.name() + " (priority " + b.priority() + ", unit " + b.unit() + ")");
        }
    }

    /** The requested (not legacy) samplers, highest priority first, ties in registration order (the assigner's order). */
    private static List<View> priorityOrder(List<View> all) {
        List<View> out = new ArrayList<>(all.stream().filter(v -> !v.legacy()).toList());
        out.sort(Comparator.comparingInt((View v) -> -v.priority()));
        return out;
    }

    private static List<View> byUnit(List<View> views) {
        List<View> out = new ArrayList<>(views);
        out.sort(Comparator.comparingInt(View::unit));
        return out;
    }

    private static View find(List<View> views, String name) {
        return views.stream().filter(v -> v.name().equals(name)).findFirst().orElseThrow();
    }

    private static OverlapGuard.Environment environment() throws Exception {
        Field none = ShaderPackState.Pack.class.getDeclaredField("NONE");
        none.setAccessible(true);
        return new OverlapGuard.Environment(true, null, null, false, (ShaderPackState.Pack) none.get(null),
                PackProfiles.Result.NONE, true);
    }

    /**
     * Forgets any earlier assignment, then freezes and resolves with a fake driver reporting these limits. Returns every
     * sampler (legacy and requested) in registration order.
     */
    static synchronized List<View> resolveWith(int combined, int fragment, int vertex) throws Exception {
        set(null, "resolved", false);
        set(null, "resolvedPublished", false);
        set(null, "frozen", List.of());
        for (Object s : entries()) {
            if (!(boolean) get(s, "legacy")) {
                set(s, "unit", -1);
            }
            set(s, "problem", null);
        }
        FakeGl.drainUnknown();
        try (FakeGl ignored = FakeGl.install(Map.of(GL20C.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS, combined,
                GL20C.GL_MAX_TEXTURE_IMAGE_UNITS, fragment, GL20C.GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS, vertex))) {
            TerrainSamplers.freeze();
        }
        assertEquals(List.of(), FakeGl.drainUnknown(), "TerrainSamplers asked the driver for limits the test does not set");
        assertTrue((boolean) get(null, "resolved"), "TerrainSamplers did not resolve with the fake context");
        List<View> out = new ArrayList<>();
        for (Object s : entries()) {
            out.add(new View(s, (String) get(s, "name"), (int) get(s, "unit"), (String) get(s, "problem"),
                    (boolean) get(s, "legacy"), (int) get(s, "priority"), (TerrainSamplers.Stage) get(s, "stage"),
                    (com.solarbiscuit.atmosphera.lib.feature.AtmosFeature) get(s, "feature")));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> entries() throws Exception {
        return new ArrayList<>((List<Object>) get(null, "ENTRIES"));
    }

    private static Object get(Object target, String name) throws Exception {
        Field f = (target == null ? TerrainSamplers.class : TerrainSamplers.Sampler.class).getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field f = (target == null ? TerrainSamplers.class : TerrainSamplers.Sampler.class).getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
