package com.solarbiscuit.atmosphera.lib.options;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.solarbiscuit.atmosphera.lib.options.Profiles.Import;
import com.solarbiscuit.atmosphera.lib.options.Profiles.Preset;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 0.21.0: saving, loading, importing, renaming and deleting profiles, the four presets every mod ships, and the lock. */
class ProfilesTest {
    private static final List<Preset> PRESETS = List.of(Preset.POTATO, Preset.LOW, Preset.MEDIUM, Preset.HIGH);
    @TempDir
    Path outside;

    @BeforeEach
    void start() throws IOException {
        FamilyBoot.boot();
        reset();
        Profiles.reload(shipped());
    }

    /** The other tests of this JVM expect defaults. */
    @AfterEach
    void reset() throws IOException {
        for (AtmosConfig config : AtmosConfig.all()) {
            for (AtmosOption<?> o : config.options()) {
                o.setIfChanged(o.fromFile(o.defaultFileValue()));
            }
        }
        try (Stream<Path> files = Files.list(Profiles.folder())) {
            for (Path file : files.toList()) {
                Files.delete(file);
            }
        }
    }

    /** The mods' preset files, read from the sources. */
    private static ResourceManager shipped() {
        return (ResourceManager) Proxy.newProxyInstance(ProfilesTest.class.getClassLoader(), new Class<?>[]{ResourceManager.class},
                (proxy, method, args) -> {
                    if (args == null || args.length != 1 || !(args[0] instanceof ResourceLocation id)) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    Path file = asset(id.getNamespace(), id.getPath());
                    return file == null ? Optional.empty() : Optional.of(new Resource(null, () -> Files.newInputStream(file)));
                });
    }

    private static Path asset(String modId, String path) throws IOException {
        try (Stream<Path> dirs = Files.list(FamilyBoot.root())) {
            return dirs.filter(d -> d.getFileName().toString().equalsIgnoreCase(modId))
                    .map(d -> d.resolve("src/main/resources/assets").resolve(modId).resolve(path)).filter(Files::isRegularFile)
                    .findFirst().orElse(null);
        }
    }

    private static AtmosConfig mod(String id) {
        return AtmosConfig.all().stream().filter(c -> c.modId().equals(id)).findFirst().orElseThrow();
    }

    private static AtmosOption<?> option(String mod, String path) {
        AtmosOption<?> o = mod(mod).option(path);
        assertNotNull(o, mod + " " + path);
        return o;
    }

    private static void put(String name, String text) throws IOException {
        Files.writeString(Profiles.folder().resolve(name + ".toml"), text);
    }

    private Path file(String name, String text) throws IOException {
        return Files.writeString(outside.resolve(name), text);
    }

    // ---- save and load ----

    @Test
    void savedSettingsComeBack() {
        AtmosOption<?> warmth = option("lumis", "lightmap.block_warmth");
        AtmosOption<?> leaves = option("gale", "waving.leaves");
        AtmosOption<?> quality = option("lumis", "shadows.quality");
        warmth.setIfChanged(0.8);
        leaves.setIfChanged(false);
        quality.setIfChanged(quality.fromFile("LOW"));
        assertTrue(Profiles.save("My sunset"));
        assertEquals("My sunset", Profiles.active());
        assertTrue(Profiles.matches("My sunset"));
        warmth.setIfChanged(0.1);
        leaves.setIfChanged(true);
        quality.setIfChanged(quality.fromFile("HIGH"));
        assertFalse(Profiles.matches("My sunset"));
        Profiles.Result result = Profiles.load("My sunset");
        assertEquals(new Profiles.Result(3, 0, 0), result);
        assertEquals(0.8, warmth.get());
        assertEquals(false, leaves.get());
        assertEquals("LOW", quality.fileValue());
        assertEquals(new Profiles.Result(0, 0, 0), Profiles.load("My sunset"), "a second load changes nothing");
    }

    @Test
    void settingsAnOlderFileLacksGoToTheirDefault() throws IOException {
        AtmosOption<?> warmth = option("lumis", "lightmap.block_warmth");
        AtmosOption<?> leaves = option("gale", "waving.leaves");
        warmth.setIfChanged(0.8);
        leaves.setIfChanged(false);
        put("Old", "[lumis.lightmap]\nsky_tint = 0.2\n");
        Profiles.Result result = Profiles.load("Old");
        assertNotNull(result);
        assertTrue(result.defaulted() > 10, "defaulted " + result.defaulted());
        assertEquals(warmth.defaultFileValue(), warmth.fileValue());
        assertEquals(0.2, option("lumis", "lightmap.sky_tint").get());
        assertEquals(false, leaves.get(), "a mod without a table keeps its settings");
    }

    @Test
    void badValuesAreSkippedAndDumpsStayOut() throws IOException {
        put("Odd", "[lumis.lightmap]\nblock_warmth = 99.0\nno_such_key = 1\n[lumis.colored_light]\ndump_colors = true\n");
        Profiles.Result result = Profiles.load("Odd");
        assertNotNull(result);
        assertEquals(2, result.skipped());
        assertEquals(false, option("lumis", "colored_light.dump_colors").get());
        assertTrue(Profiles.save("Clean"));
        assertFalse(Profiles.export("Clean").contains("dump_colors"));
    }

    @Test
    void brokenFilesChangeNothing() throws IOException {
        put("Broken", "[lumis\nnot toml");
        assertNull(Profiles.load("Broken"));
        assertNull(Profiles.load("Not there"));
        assertNull(Profiles.load("../atmospheralib-client"));
        Files.write(Profiles.folder().resolve("Huge.toml"), new byte[(2 << 20) + 1]);
        assertNull(Profiles.load("Huge"));
    }

    @Test
    void aSavedFileSaysItsFormatAndHasNoLeftovers() throws IOException {
        assertTrue(Profiles.save("One"));
        assertTrue(Profiles.save("One"), "over itself");
        CommentedConfig root = TomlFormat.instance().createParser().parse(Profiles.export("One"));
        assertEquals(1, root.<Number>get("profile.format").intValue());
        try (Stream<Path> files = Files.list(Profiles.folder())) {
            assertEquals(List.of("One.toml"), files.map(f -> f.getFileName().toString()).toList());
        }
    }

    // ---- names ----

    @Test
    void names() {
        for (String bad : List.of("", " ", "a/b", "..", "x.toml", "Low", "potato", "custom", " a", "a ", "CON", "com1", "a".repeat(41))) {
            assertFalse(Profiles.validName(bad), "'" + bad + "'");
        }
        for (String good : List.of("Sunset", "My sun_2-b", "Lowest", "console")) {
            assertTrue(Profiles.validName(good), good);
        }
        assertEquals("Sunset 1", Profiles.cleanName("Sunset (1)"));
        assertEquals("high profile", Profiles.cleanName("high"));
        assertEquals("nul profile", Profiles.cleanName("nul"));
        assertEquals("Imported", Profiles.cleanName("???"));
        for (String any : List.of("a".repeat(200), "a\u00e9b", "-- .. --", "Potato", "x".repeat(31) + " y")) {
            assertTrue(Profiles.validName(Profiles.cleanName(any)), any);
        }
    }

    // ---- import ----

    @Test
    void aDroppedFileIsCopiedAndNotApplied() throws IOException {
        AtmosOption<?> warmth = option("lumis", "lightmap.block_warmth");
        Object before = warmth.get();
        Path file = file("Shared (1).TOML", "\uFEFF[lumis.lightmap]\r\nblock_warmth = 0.75\r\n");
        assertEquals(new Profiles.Imported(Import.DONE, "Shared 1"), Profiles.importFile(file, false));
        assertEquals(before, warmth.get());
        assertEquals(List.of("Shared 1"), Profiles.list());
        assertTrue(Files.exists(file));
        assertNotNull(Profiles.load("Shared 1"));
        assertEquals(0.75, warmth.get());
    }

    @Test
    void aTakenNameNeedsConsent() throws IOException {
        put("Mine", "[gale.waving]\nleaves = true\n");
        Path file = file("mine.toml", "[gale.waving]\nleaves = false\n");
        assertEquals(new Profiles.Imported(Import.EXISTS, "Mine"), Profiles.importFile(file, false));
        assertTrue(Profiles.export("Mine").contains("true"));
        assertEquals(new Profiles.Imported(Import.DONE, "Mine"), Profiles.importFile(file, true));
        assertTrue(Profiles.export("Mine").contains("false"));
        assertEquals(List.of("Mine"), Profiles.list());
    }

    @Test
    void whatIsNoProfileIsRefused() throws IOException {
        assertEquals(Import.NOT_A_FILE, Profiles.importFile(file("a.txt", "[lumis]\n"), false).state());
        assertEquals(Import.NOT_A_FILE, Profiles.importFile(Files.createDirectory(outside.resolve("dir.toml")), false).state());
        assertEquals(Import.NOT_A_FILE, Profiles.importFile(outside.resolve("gone.toml"), false).state());
        assertEquals(Import.NO_SETTINGS, Profiles.importFile(file("b.toml", "[create]\nx = 1\n"), false).state());
        assertEquals(Import.NO_SETTINGS, Profiles.importFile(file("c.toml", ""), false).state());
        assertEquals(Import.NOT_READABLE, Profiles.importFile(file("d.toml", "[lumis\n"), false).state());
        Path binary = Files.write(outside.resolve("e.toml"), new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 1});
        assertEquals(Import.NOT_READABLE, Profiles.importFile(binary, false).state());
        Path huge = Files.write(outside.resolve("f.toml"), new byte[(2 << 20) + 1]);
        assertEquals(Import.TOO_LARGE, Profiles.importFile(huge, false).state());
        assertEquals(List.of(), Profiles.list());
    }

    /** 0.24.0: refused, instead of running out of stack on the render thread. */
    @Test
    void aProfileThatIsNestedTooDeepIsRefused() throws IOException {
        String deep = "[gale" + ".a".repeat(3000) + "]\nleaves = false\n";
        put("Deep", deep);
        assertNull(Profiles.load("Deep"));
        assertFalse(Profiles.matches("Deep"));
        assertEquals(Import.NOT_READABLE, Profiles.importText(deep, "Other", false).state());
        put("Flat", "[gale.waving]\nleaves = false\n");
        assertNotNull(Profiles.load("Flat"));
    }

    /** 0.24.0: the size of a text is what its file will have. */
    @Test
    void theSizeOfATextIsMeasuredInBytes() {
        String text = "[gale.waving]\nleaves = false\n# ";
        assertEquals(Import.TOO_LARGE, Profiles.importText(text + "\u00e9".repeat((1 << 20) + 1), "Accents", false).state());
        assertEquals(Import.DONE, Profiles.importText(text + "\u00e9".repeat(1 << 19), "Fewer", false).state());
        assertNotNull(Profiles.load("Fewer"));
    }

    @Test
    void aLinkIsRefused() throws IOException {
        Path target = file("real.toml", "[gale.waving]\nleaves = false\n");
        Path link = outside.resolve("link.toml");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "this account may not make links");
        }
        assertEquals(Import.NOT_A_FILE, Profiles.importFile(link, false).state());
    }

    @Test
    void aFileFromTheFolderItselfIsFine() throws IOException {
        put("Here", "[gale.waving]\nleaves = false\n");
        assertEquals(new Profiles.Imported(Import.DONE, "Here"), Profiles.importFile(Profiles.folder().resolve("Here.toml"), false));
        assertEquals(List.of("Here"), Profiles.list());
    }

    @Test
    void copiedTextComesBack() {
        option("gale", "waving.leaves").setIfChanged(false);
        assertTrue(Profiles.save("Share"));
        String text = Profiles.export("Share");
        assertEquals(new Profiles.Imported(Import.DONE, "Pasted"), Profiles.importText(text, "Pasted", false));
        assertEquals(text, Profiles.export("Pasted"));
        assertEquals(Import.NO_SETTINGS, Profiles.importText("", "Empty", false).state());
        assertEquals(Import.NOT_READABLE, Profiles.importText("hello there", "Chat", false).state());
    }

    // ---- rename and delete ----

    @Test
    void renameAndDelete() throws IOException {
        assertTrue(Profiles.save("First"));
        put("Second", "[gale]\n");
        assertFalse(Profiles.rename("First", "second"), "taken");
        assertFalse(Profiles.rename("First", "low"), "a preset's name");
        assertFalse(Profiles.rename("Gone", "New"), "no such file");
        assertTrue(Profiles.rename("First", "FIRST"), "only the case");
        assertEquals(List.of("FIRST", "Second"), Profiles.list());
        assertEquals("FIRST", Profiles.active());
        assertFalse(Profiles.delete("../FIRST"));
        assertTrue(Profiles.delete("FIRST"));
        assertEquals("", Profiles.active());
        assertEquals(List.of("Second"), Profiles.list());
    }

    // ---- presets ----

    @Test
    void everyModShipsPresets() {
        for (String id : FamilyBoot.MOD_IDS) {
            assertEquals(!id.equals("atmospheralib"), Profiles.hasPresets(id), id);
        }
    }

    @Test
    void presetFilesNameOnlyRealSettingsAndValues() throws IOException {
        List<String> problems = new ArrayList<>();
        for (AtmosConfig config : AtmosConfig.all()) {
            for (Preset preset : PRESETS) {
                Path file = asset(config.modId(), "profiles/" + preset.name().toLowerCase(Locale.ROOT) + ".json");
                if (file == null) {
                    continue;
                }
                com.google.gson.JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject().entrySet().forEach(e -> {
                    AtmosOption<?> o = config.option(e.getKey());
                    var p = e.getValue().getAsJsonPrimitive();
                    Object raw = p.isBoolean() ? (Object) p.getAsBoolean() : p.isNumber() ? (Object) p.getAsDouble() : p.getAsString();
                    if (o == null || o.fromFile(raw) == null) {
                        problems.add(config.modId() + " " + preset + " " + e);
                    }
                });
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void presetsApplyOnceFromAnywhere() {
        for (Preset from : PRESETS) {
            for (Preset to : PRESETS) {
                Profiles.applyFamily(from);
                Profiles.applyFamily(to);
                assertEquals(to, Profiles.currentFamily(), from + " to " + to);
                assertEquals(0, Profiles.applyFamily(to), to + " twice");
            }
        }
    }

    @Test
    void whatThePlayerSwitchedOffStaysOffUnlessPotatoDidIt() {
        AtmosOption<?> bloom = option("lumis", "lens.bloom_enabled");
        Profiles.applyFamily(Preset.HIGH);
        bloom.setIfChanged(false);
        Profiles.applyFamily(Preset.MEDIUM);
        assertEquals(false, bloom.get(), "the player's own choice");
        assertEquals(Preset.MEDIUM, Profiles.currentFamily());
        bloom.setIfChanged(true);
        Profiles.applyFamily(Preset.POTATO);
        assertEquals(false, bloom.get());
        Profiles.applyFamily(Preset.LOW);
        assertEquals(true, bloom.get(), "Potato's choice is taken back");
    }

    /** Atmosphera 0.25.0: Potato has no clouds of ours, the others one quality each, and a saved profile brings everything back. */
    @Test
    void cloudsFollowPresetsAndProfiles() {
        AtmosOption<?> clouds = option("atmosphera", "clouds.enabled");
        AtmosOption<?> quality = option("atmosphera", "clouds.quality");
        AtmosOption<?> amount = option("atmosphera", "clouds.amount");
        amount.setIfChanged(0.4);
        for (Preset preset : PRESETS) {
            Profiles.applyFamily(preset);
            assertEquals(preset != Preset.POTATO, clouds.get(), preset.name());
            assertEquals(preset == Preset.POTATO ? "LOW" : preset.name(), quality.fileValue(), preset.name());
            assertEquals(0.4, amount.get(), "a matter of taste, no preset touches it");
        }
        Profiles.applyFamily(Preset.POTATO);
        Profiles.applyFamily(Preset.MEDIUM);
        assertEquals(true, clouds.get(), "Potato's choice is taken back");
        clouds.setIfChanged(false);
        Profiles.applyFamily(Preset.HIGH);
        assertEquals(false, clouds.get(), "the player's own choice");
        AtmosOption<?> off = option("atmosphera", "clouds.when_off");
        off.setIfChanged(off.fromFile("NONE"));
        assertTrue(Profiles.save("Bare sky"));
        for (AtmosOption<?> o : mod("atmosphera").options()) {
            o.setIfChanged(o.fromFile(o.defaultFileValue()));
        }
        assertEquals(true, clouds.get());
        assertNotNull(Profiles.load("Bare sky"));
        assertEquals(false, clouds.get());
        assertEquals("NONE", off.fileValue());
        assertEquals("HIGH", quality.fileValue());
        assertEquals(0.4, amount.get());
        assertTrue(Profiles.matches("Bare sky"));
    }

    // ---- lock ----

    @Test
    void aLockedProfileHoldsAndBlocks() throws IOException {
        AtmosOption<?> leaves = option("gale", "waving.leaves");
        AtmosOption<?> plants = option("gale", "waving.plants");
        put("Pack", "[gale.waving]\nleaves = false\n");
        HomeOptions.locked.setIfChanged(true);
        HomeOptions.lockedProfile.setIfChanged("Pack");
        plants.setIfChanged(false);
        assertTrue(Profiles.enforceLock());
        assertEquals(false, leaves.get());
        assertEquals(false, plants.get(), "a setting the modpack did not name is left alone");
        Path file = file("New.toml", "[gale.waving]\nleaves = true\n");
        assertEquals(Import.LOCKED, Profiles.importFile(file, true).state());
        assertFalse(Profiles.rename("Pack", "Other"));
        assertFalse(Profiles.delete("Pack"));
        assertEquals(List.of("Pack"), Profiles.list());
        HomeOptions.lockedProfile.setIfChanged("potato");
        assertTrue(Profiles.enforceLock());
        assertEquals(Set.of(Preset.POTATO), Set.of(Profiles.currentFamily()));
    }
}
