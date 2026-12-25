package com.solarbiscuit.atmosphera.lib.options;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ConfigTracker;
import net.minecraftforge.fml.config.ModConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 0.23.0 "Plain words": every setting in every TOML of the family explains itself. Each comment says the name in the game and
 * where it is, what the setting does, what each value of a choice means, the default, what 1.0 stands for and when a change
 * applies; master switches and quality choices also say what they cost. Nothing about past releases, American spelling. And
 * the new comments never touch a value a player has set.
 */
class TomlCommentsTest {
    private static final Pattern FIRST_LINE = Pattern.compile("^ (.+) \\((?:in game: .+ > .+|only in this file)\\)$");
    /** 0.12.1 and the like: what changed in a release belongs in the changelog. "NeoVoxy 1.44.1 or newer" is a need, not history. */
    private static final Pattern HISTORY = Pattern.compile("(?<![\\d.])\\d+\\.\\d+\\.\\d+(?![\\d.]| or newer)|\\bas before\\b|\\bsince \\d|earlier versions?\\b");
    private static final Pattern BRITISH = Pattern.compile("(?i)colour|grey|centre|\\bmetres?\\b|kilometre|behaviour|neighbour|favour"
            + "|\\b(?:real|recogn|organ|initial|normal|character|optim|minim|maxim|custom)is(?:e|ed|es|ing|ation)\\b");
    /** Choices by these names set how much work is done, so their comment has a cost. */
    private static final Pattern QUALITY = Pattern.compile("Quality|Detail|Resolution");

    /** One key of one file. */
    private record Entry(String file, String path, ForgeConfigSpec.ValueSpec spec, AtmosOption<?> option, boolean master) {
        List<String> comment() {
            return spec.getComment() == null ? List.of() : Arrays.asList(spec.getComment().split("\n"));
        }

        @Override
        public String toString() {
            return file + " " + path;
        }
    }

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @Test
    void everySettingExplainsItself() {
        List<String> problems = new ArrayList<>();
        List<Entry> entries = entries();
        assertTrue(entries.size() > 280, "only " + entries.size() + " settings found");
        for (Entry entry : entries) {
            problems(entry).forEach(p -> problems.add(entry + ": " + p));
        }
        assertTrue(problems.isEmpty(), problems.size() + " problem(s)\n" + String.join("\n", problems));
    }

    @Test
    void everySectionHasAPlainComment() {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, ForgeConfigSpec> file : specs().entrySet()) {
            Set<List<String>> sections = new java.util.LinkedHashSet<>();
            for (String leaf : ClientTomlTest.leaves(FamilyBoot.defaults(file.getValue()))) {
                List<String> path = List.of(leaf.split("\\."));
                if (path.size() > 1) {
                    sections.add(path.subList(0, path.size() - 1));
                }
            }
            for (List<String> section : sections) {
                String comment = file.getValue().getLevelComment(section);
                String where = file.getKey() + " [" + String.join(".", section) + "]";
                if (comment == null || comment.isBlank()) {
                    problems.add(where + ": no comment");
                } else {
                    wording(comment).forEach(p -> problems.add(where + ": " + p));
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** Forge rewrites a file whose comments differ from the spec's. After one start they must agree, or it does so at every start. */
    @Test
    void aWrittenFileIsNotRewritten() {
        for (Map.Entry<String, ForgeConfigSpec> file : specs().entrySet()) {
            String text = TomlFormat.instance().createWriter().writeToString(FamilyBoot.defaults(file.getValue()));
            for (String eol : List.of("\n", "\r\n")) {
                CommentedConfig read = parse(text.replace("\r\n", "\n").replace("\n", eol));
                assertTrue(file.getValue().isCorrect(read), file.getKey() + ": rewritten at every start");
            }
        }
    }

    /** A player's file from before 0.23.0: other comments, no value at its default. Every value must survive. */
    @Test
    void anOldFileKeepsEveryValue() {
        int checked = 0;
        for (Map.Entry<String, ForgeConfigSpec> file : specs().entrySet()) {
            CommentedConfig old = FamilyBoot.defaults(file.getValue());
            Map<List<String>, Object> set = new LinkedHashMap<>();
            for (String leaf : ClientTomlTest.leaves(old)) {
                List<String> path = List.of(leaf.split("\\."));
                Object other = notTheDefault(file.getValue().getSpec().get(path));
                old.set(path, other);
                old.setComment(path, "Text of an older version.");
                set.put(path, other);
            }
            CommentedConfig read = parse(TomlFormat.instance().createWriter().writeToString(old));
            assertTrue(!file.getValue().isCorrect(read), file.getKey() + ": the old comments should be replaced");
            assertEquals(0, file.getValue().correct(read), file.getKey() + ": values changed with the comments");
            for (Map.Entry<List<String>, Object> e : set.entrySet()) {
                assertEquals(String.valueOf(e.getValue()), String.valueOf((Object) read.get(e.getKey())), file.getKey() + " " + e.getKey());
                assertTrue(!read.getComment(e.getKey()).contains("older version"), file.getKey() + " " + e.getKey() + ": old comment kept");
                checked++;
            }
            assertTrue(file.getValue().isCorrect(read), file.getKey() + ": still not correct after one pass");
        }
        assertTrue(checked > 280, "only " + checked + " values checked");
    }

    /** The same with a real folder, which is only read: set ATMOS_TEST_CONFIGS to a copy of a config/Atmosphera folder. */
    @Test
    void aRealFolderKeepsEveryValue() throws Exception {
        String folder = System.getenv("ATMOS_TEST_CONFIGS");
        Assumptions.assumeTrue(folder != null && !folder.isBlank(), "ATMOS_TEST_CONFIGS is not set");
        List<String> lost = new ArrayList<>();
        int files = 0;
        int kept = 0;
        int notDefault = 0;
        for (Map.Entry<String, ForgeConfigSpec> file : specs().entrySet()) {
            Path path = Path.of(folder, file.getKey());
            if (!Files.exists(path)) {
                continue;
            }
            files++;
            CommentedConfig before = parse(Files.readString(path));
            CommentedConfig after = parse(Files.readString(path));
            CommentedConfig defaults = FamilyBoot.defaults(file.getValue());
            file.getValue().correct(after);
            for (String leaf : ClientTomlTest.leaves(before)) {
                List<String> at = List.of(leaf.split("\\."));
                String old = String.valueOf((Object) before.get(at));
                if (!old.equals(String.valueOf((Object) after.get(at)))) {
                    lost.add(file.getKey() + " " + leaf + ": " + old + " became " + after.get(at));
                } else {
                    kept++;
                    notDefault += old.equals(String.valueOf((Object) defaults.get(at))) ? 0 : 1;
                }
            }
            assertTrue(file.getValue().isCorrect(after), file.getKey() + ": still not correct after one pass");
        }
        System.out.println("ATMOS_TEST_CONFIGS: " + files + " files, " + kept + " values kept, " + notDefault + " of them not at the default, "
                + lost.size() + " lost");
        assertTrue(files > 0, "no family file in " + folder);
        assertTrue(lost.isEmpty(), String.join("\n", lost));
    }

    @Test
    void theReadmeNamesEveryFileAndShowsARealSetting() {
        String readme = ConfigReadme.text();
        for (String file : specs().keySet()) {
            assertTrue(readme.contains(file), "README.txt does not name " + file);
        }
        assertEquals(List.of(), wording(readme));
        for (String line : readme.split("\\R")) {
            assertTrue(line.length() <= TomlComments.WIDTH, "README.txt line too long: " + line);
        }
        Entry example = entries().stream().filter(e -> e.path().equals("air.haze_limit")).findFirst().orElseThrow();
        StringBuilder shown = new StringBuilder();
        for (String line : example.comment()) {
            shown.append('#').append(line).append(' ');
        }
        assertTrue(squash(readme).contains(squash(shown.toString())), "README.txt's example is not the comment in the file:\n" + shown);
    }

    @Test
    void theBuilderPutsEachPartOnItsLine() {
        assertArrayEquals(new String[]{" Thickness (in game: Atmosphera > Clouds)", " How thick.", " 1.0 = 100%. Default: 0.025 (2.5%). Applies at once.",
                        " Cost: none."},
                TomlComments.of("Thickness").inGame("Atmosphera > Clouds").about("How thick.").percent(0.025).cost("none.").lines());
        assertArrayEquals(new String[]{" Tier (only in this file)", " Which tier.", "   LIVE: now.", "   RECOMPILE: soon.", "   REMESH: later.",
                        " Default: LIVE. " + TomlComments.REMESH},
                TomlComments.of("Tier").about("Which tier.").values(ChangeTier.values(), "now.", "soon.", "later.")
                        .plain(ChangeTier.LIVE).applies(ChangeTier.REMESH).lines());
        assertThrows(IllegalArgumentException.class, () -> TomlComments.of("Tier").values(ChangeTier.values(), "now."));
        for (String line : TomlComments.section("word ".repeat(80))) {
            assertTrue(line.length() <= TomlComments.WIDTH && line.startsWith(" word"), line);
        }
    }

    /** The checks themselves: each kind of gap is found. */
    @Test
    void theWordingChecksFindWhatTheyShould() {
        assertTrue(wording("How strong the colour is.").size() == 1);
        assertTrue(wording("0.12.1: 100% is what 44% was.").size() == 1);
        assertTrue(wording("Off: GLSL 3.30, as before.").size() == 1);
        assertEquals(List.of(), wording("Needs NeoVoxy 1.44.1 or newer."));
        assertEquals(List.of(), wording("Compiled as GLSL 4.60 on OpenGL 4.6; otherwise the size, 0.5 to 1.5, gives the color."));
    }

    // ---- helpers ----

    private static List<String> problems(Entry entry) {
        List<String> out = new ArrayList<>();
        List<String> lines = entry.comment();
        if (lines.isEmpty()) {
            return List.of("no comment");
        }
        String all = String.join("\n", lines);
        if (!FIRST_LINE.matcher(lines.get(0)).matches()) {
            out.add("the first line does not say its name and place: " + lines.get(0));
        }
        if (entry.option() != null && entry.option().isFileOnly() && !lines.get(0).endsWith("(only in this file)")) {
            // a switch for a whole mod shows in the game once that mod is installed
            if (entry.option().moduleId == null) {
                out.add("not in the game, but the comment says so");
            }
        }
        if (!all.contains("Default: ")) {
            out.add("no default");
        }
        if (!all.contains("Applies ")) {
            out.add("does not say when a change applies");
        }
        Object def = entry.spec().getDefault();
        if (def instanceof Double && !all.contains("1.0 = 100%")) {
            out.add("does not say what 1.0 means");
        }
        if (def instanceof Enum<?> e) {
            for (Object constant : e.getDeclaringClass().getEnumConstants()) {
                String name = ((Enum<?>) constant).name();
                if (lines.stream().noneMatch(l -> l.startsWith("   " + name + ": ") && l.length() > name.length() + 10)) {
                    out.add("value " + name + " is not explained");
                }
            }
        }
        if (needsCost(entry, def) && !all.contains("\n Cost: ")) {
            out.add("no cost");
        }
        for (String line : lines) {
            if (line.isBlank()) {
                out.add("a blank line");
            }
            if (line.startsWith(" ") && line.length() > TomlComments.WIDTH) {
                out.add("line too long: " + line);
            }
        }
        out.addAll(wording(all));
        return out;
    }

    private static boolean needsCost(Entry entry, Object def) {
        return entry.master() || def instanceof Enum<?> e && QUALITY.matcher(e.getDeclaringClass().getSimpleName()).find();
    }

    private static List<String> wording(String text) {
        List<String> out = new ArrayList<>();
        Matcher history = HISTORY.matcher(text);
        if (history.find()) {
            out.add("release history: \"" + history.group() + "\"");
        }
        Matcher british = BRITISH.matcher(text);
        if (british.find()) {
            out.add("British spelling: \"" + british.group() + "\"");
        }
        return out;
    }

    /** Every TOML the family registers, by file name. */
    private static Map<String, ForgeConfigSpec> specs() {
        Map<String, ForgeConfigSpec> out = new LinkedHashMap<>();
        for (AtmosConfig config : AtmosConfig.all()) {
            out.put(config.modId() + "-client.toml", FamilyBoot.spec(config));
        }
        for (ModConfig.Type type : List.of(ModConfig.Type.COMMON, ModConfig.Type.SERVER)) {
            for (ModConfig config : ConfigTracker.INSTANCE.configSets().getOrDefault(type, Set.of())) {
                if (FamilyBoot.MOD_IDS.contains(config.getModId())) {
                    String name = config.getFileName();
                    out.put(name.substring(name.lastIndexOf('/') + 1), (ForgeConfigSpec) config.getSpec());
                }
            }
        }
        return out;
    }

    private static List<Entry> entries() {
        Map<String, AtmosOption<?>> options = new LinkedHashMap<>();
        Set<String> masters = new TreeSet<>();
        for (AtmosConfig config : AtmosConfig.all()) {
            String file = config.modId() + "-client.toml ";
            config.options().forEach(o -> options.put(file + o.path(), o));
            for (AtmosConfig.Page page : config.pages()) {
                page.groups().stream().filter(g -> g.master() != null).forEach(g -> masters.add(file + g.master().path()));
            }
            // a feature switch that is not the first of its group has no title row, but it is a master switch as well
            config.options().stream().filter(config::isOverlapSwitch)
                    .forEach(o -> masters.add(file + o.path().replace("_respect_overlap", "")));
        }
        List<Entry> out = new ArrayList<>();
        for (Map.Entry<String, ForgeConfigSpec> file : specs().entrySet()) {
            for (String leaf : ClientTomlTest.leaves(FamilyBoot.defaults(file.getValue()))) {
                String id = file.getKey() + " " + leaf;
                Object spec = file.getValue().getSpec().get(List.of(leaf.split("\\.")));
                out.add(new Entry(file.getKey(), leaf, (ForgeConfigSpec.ValueSpec) spec, options.get(id), masters.contains(id)));
            }
        }
        return out;
    }

    private static Object notTheDefault(Object rule) {
        ForgeConfigSpec.ValueSpec spec = (ForgeConfigSpec.ValueSpec) rule;
        Object def = spec.getDefault();
        List<Object> tries = new ArrayList<>();
        if (def instanceof Boolean b) {
            tries.add(!b);
        } else if (def instanceof Enum<?> e) {
            for (Object constant : e.getDeclaringClass().getEnumConstants()) {
                if (constant != def) {
                    tries.add(((Enum<?>) constant).name());
                }
            }
        } else if (def instanceof Integer || def instanceof Double) {
            tries.add(spec.getRange().getMax());
            tries.add(spec.getRange().getMin());
        } else if (def instanceof List<?>) {
            tries.add(List.of("minecraft:stone", "minecraft:dirt"));
        } else {
            tries.add("#123456");
        }
        return tries.stream().filter(v -> !v.equals(def) && spec.test(v)).findFirst()
                .orElseThrow(() -> new AssertionError("no second value for a setting with the default " + def));
    }

    private static CommentedConfig parse(String text) {
        UnmodifiableConfig parsed = TomlFormat.instance().createParser().parse(text);
        return (CommentedConfig) parsed;
    }

    private static String squash(String text) {
        return text.replaceAll("[#\\s]+", " ").trim();
    }
}
