package com.solarbiscuit.atmosphera.lib.options;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ConfigTracker;
import net.minecraftforge.fml.config.ModConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each mod's client TOML ({@code config/Atmosphera/<modid>-client.toml}) as Forge writes it on first start: it parses
 * back to the same keys, every value is valid for the spec, and every key is an {@link AtmosOption} with a
 * {@link ChangeTier} (a key without one is never applied live, recompiled or remeshed). The test TOMLs under
 * {@code tools/<mod>/configs} must name only keys that exist: a stale key does nothing, silently.
 */
class ClientTomlTest {
    /**
     * Sections a mod declares only under a dev flag, so this boot does not see their keys: AtmospheraLib's [debug]
     * needs debug_features=true (LibConfig.DEBUG_FEATURES; tools/AtmospheraLib/configs/phase1_debug.toml sets it).
     */
    static final Map<String, String> FLAG_ONLY_SECTIONS = Map.of("atmospheralib", "debug.");

    /**
     * Stale keys known when this test was written (2026-12-18), per test TOML: fix the file, then delete the entry.
     * Ratchet: a new stale key fails, and so does an entry that is no longer stale.
     * torrente_default.toml: caustics.strength became caustics.intensity in Torrente's 2026-11-02 rescale (T-TOR-012).
     */
    static final Map<String, Set<String>> KNOWN_STALE = Map.of();

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @Test
    void everyModHasOneClientToml() {
        Set<String> mods = AtmosConfig.all().stream().map(AtmosConfig::modId).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(new TreeSet<>(FamilyBoot.MOD_IDS), mods, "mods with an Atmosphera client config");
        assertEquals(mods.size(), AtmosConfig.all().size(), "one client config per mod");
    }

    @Test
    void defaultTomlRoundTripsAndEveryKeyHasATier() {
        for (AtmosConfig config : AtmosConfig.all()) {
            ForgeConfigSpec spec = FamilyBoot.spec(config);
            assertNotNull(spec, config.modId() + ": not registered");
            CommentedConfig defaults = FamilyBoot.defaults(spec);
            String text = TomlFormat.instance().createWriter().writeToString(defaults);
            CommentedConfig parsed = TomlFormat.instance().createParser().parse(text);
            String file = config.modId() + "-client.toml";
            assertTrue(spec.isCorrect(parsed), file + ": the written defaults are not valid for the spec");
            Set<String> keys = leaves(parsed);
            assertEquals(leaves(defaults), keys, file + ": keys lost or changed in the TOML round trip");
            assertFalse(keys.isEmpty(), file + " has no keys");

            Map<String, ChangeTier> tiers = new HashMap<>();
            for (AtmosOption<?> option : config.options()) {
                tiers.put(option.path(), option.tier());
            }
            List<String> untiered = keys.stream().filter(k -> tiers.get(k) == null).toList();
            assertTrue(untiered.isEmpty(), file + ": keys without an AtmosOption and change tier: " + untiered);
            List<String> unwritten = tiers.keySet().stream().filter(k -> !keys.contains(k)).sorted().toList();
            assertTrue(unwritten.isEmpty(), file + ": options with no key in the file: " + unwritten);
        }
    }

    @Test
    void everyFamilyClientConfigIsAnAtmosConfig() {
        Set<ForgeConfigSpec> atmos = AtmosConfig.all().stream().map(FamilyBoot::spec).collect(Collectors.toSet());
        Collection<ModConfig> client = ConfigTracker.INSTANCE.configSets().get(ModConfig.Type.CLIENT);
        List<String> raw = new ArrayList<>();
        for (ModConfig config : client) {
            if (FamilyBoot.MOD_IDS.contains(config.getModId()) && !atmos.contains(config.getSpec())) {
                raw.add(config.getModId() + " " + config.getFileName());
            }
        }
        assertTrue(raw.isEmpty(), "client configs registered past AtmosConfig (their keys have no change tier): " + raw);
    }

    @Test
    void testTomlsNameOnlyExistingKeys() throws IOException {
        Path tools = FamilyBoot.root().resolve("tools");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(tools), "no tools/ folder (not in git)");
        Map<String, Set<String>> keysByMod = new HashMap<>();
        for (AtmosConfig config : AtmosConfig.all()) {
            keysByMod.put(config.modId(), config.options().stream().map(AtmosOption::path).collect(Collectors.toSet()));
        }
        // 2026-12-24: a test TOML can also be a mod's common or server config (stratos_blizzard_on.toml)
        for (ModConfig.Type type : List.of(ModConfig.Type.COMMON, ModConfig.Type.SERVER)) {
            for (ModConfig config : ConfigTracker.INSTANCE.configSets().getOrDefault(type, Set.of())) {
                if (FamilyBoot.MOD_IDS.contains(config.getModId())) {
                    keysByMod.put(config.getModId() + " (" + config.getFileName() + ")",
                            leaves(FamilyBoot.defaults((ForgeConfigSpec) config.getSpec())));
                }
            }
        }
        List<String> problems = new ArrayList<>();
        int files = 0;
        try (Stream<Path> s = Files.list(tools)) {
            for (Path dir : s.filter(d -> Files.isDirectory(d.resolve("configs"))).sorted().toList()) {
                try (Stream<Path> f = Files.list(dir.resolve("configs"))) {
                    for (Path toml : f.filter(p -> p.toString().endsWith(".toml")).sorted().toList()) {
                        files++;
                        String rel = FamilyBoot.root().relativize(toml).toString().replace('\\', '/');
                        String problem = stale(Files.readString(toml), keysByMod, KNOWN_STALE.getOrDefault(rel, Set.of()));
                        if (problem != null) {
                            problems.add(rel + ": " + problem);
                        }
                    }
                }
            }
        }
        assertTrue(files > 0, "no test TOMLs found under " + tools);
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void oracleCatchesAStaleKey() {
        Map<String, Set<String>> keys = Map.of("gale", Set.of("waving.enabled", "waving.leaves"),
                "atmospheralib", Set.of("general.gpu_timers"));
        assertEquals(null, stale("[waving]\nleaves = true\n", keys, Set.of()));
        assertEquals(null, stale("# comment only\n", keys, Set.of()));
        assertTrue(stale("[waving]\nleaves = true\nleafs = false\n", keys, Set.of()).contains("waving.leafs"));
        assertEquals(null, stale("[waving]\nleaves = true\nleafs = false\n", keys, Set.of("waving.leafs")));
        assertTrue(stale("[waving]\nleaves = true\n", keys, Set.of("waving.leafs")).contains("no longer stale"));
        assertEquals(null, stale("[general]\ngpu_timers = true\n[debug]\nleaf_wave = true\n", keys, Set.of()));
        assertTrue(stale("not toml [[", keys, Set.of()).startsWith("does not parse"));
    }

    // ---- helpers ----

    /**
     * Null when every key of the TOML belongs to one mod's config (the mod with the most of them), apart from its
     * flag-only sections and the {@code known} stale keys; otherwise what is wrong. A file of comments only is fine
     * (the mod fills in its defaults).
     */
    static String stale(String text, Map<String, Set<String>> keysByMod, Set<String> known) {
        Set<String> keys;
        try {
            keys = leaves(TomlFormat.instance().createParser().parse(text));
        } catch (RuntimeException e) {
            return "does not parse: " + e.getMessage();
        }
        if (keys.isEmpty()) {
            return known.isEmpty() ? null : "known stale keys no longer stale, delete them from KNOWN_STALE: " + known;
        }
        String best = null;
        int bestHits = -1;
        for (Map.Entry<String, Set<String>> mod : keysByMod.entrySet()) {
            int hits = (int) keys.stream().filter(mod.getValue()::contains).count();
            if (hits > bestHits) {
                best = mod.getKey();
                bestHits = hits;
            }
        }
        Set<String> real = keysByMod.get(best);
        String flagOnly = FLAG_ONLY_SECTIONS.get(best);
        List<String> unknown = keys.stream().filter(k -> !real.contains(k))
                .filter(k -> flagOnly == null || !k.startsWith(flagOnly)).sorted().toList();
        List<String> fresh = unknown.stream().filter(k -> !known.contains(k)).toList();
        List<String> fixed = known.stream().filter(k -> !unknown.contains(k)).sorted().toList();
        if (!fresh.isEmpty()) {
            return bestHits == 0 ? "no registered config has any of its keys (is its mod's config missing?): " + fresh
                    : "keys " + best + " does not have: " + fresh;
        }
        return fixed.isEmpty() ? null : "known stale keys no longer stale, delete them from KNOWN_STALE: " + fixed;
    }

    /** Dotted paths of every value that is not itself a table. */
    static Set<String> leaves(UnmodifiableConfig config) {
        Set<String> out = new TreeSet<>();
        collect(config, "", out);
        return out;
    }

    private static void collect(UnmodifiableConfig config, String prefix, Set<String> out) {
        for (UnmodifiableConfig.Entry e : config.entrySet()) {
            String path = prefix + e.getKey();
            Object value = e.getValue();
            if (value instanceof Config sub) {
                collect(sub, path + ".", out);
            } else {
                out.add(path);
            }
        }
    }
}
