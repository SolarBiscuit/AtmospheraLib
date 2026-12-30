package com.solarbiscuit.atmosphera.lib.options;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraftforge.fml.ModList;

import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Settings profiles of the whole family (0.15.0).
 * <ul>
 *   <li><b>Presets</b> Low, Medium and High: each mod ships {@code assets/<modid>/profiles/{low,medium,high}.json}, flat
 *   {@code "section.key": value} entries. The keys found in any of a mod's three files are the ones its presets own:
 *   applying one sets them to the file's value, or to the default where that file leaves them out. Every other setting
 *   (styles, colors, strengths) is left alone. Settings that match no preset are "Custom".</li>
 *   <li><b>Potato</b> (0.21.0, {@code potato.json}, optional: without it Low is used): Low and less. It may also switch off
 *   effects that are a matter of taste in the others (bloom, light shafts). Those keys are its own: another preset puts
 *   them back to the default only when the mod was at Potato, so an effect a player switched off stays off.</li>
 *   <li><b>Custom profiles</b>: {@code config/Atmosphera/profiles/<name>.toml}, every setting of every mod, a table per
 *   mod. Files may be added or edited while the game runs; a value that is unknown or out of range is skipped, a setting
 *   the file does not have (it is older) goes to its default, a mod without a table keeps its settings (0.21.0).</li>
 *   <li><b>Lock</b> ({@code [profiles] locked, locked_profile}): for modpacks. The profile's values are put back on
 *   every save, file edit and start, and the settings screens are read-only.</li>
 * </ul>
 * Applying goes through the options, so it costs and behaves like the same edits made by hand. Render thread.
 */
public final class Profiles {
    public enum Preset { POTATO, LOW, MEDIUM, HIGH, CUSTOM }

    /** What applying a profile did; {@code defaulted}: settings the file did not have, now at their default (0.21.0). */
    public record Result(int changed, int skipped, int defaulted) {
    }

    /** 0.21.0: what became of a file or text to import. */
    public enum Import { DONE, EXISTS, LOCKED, NOT_A_FILE, TOO_LARGE, NOT_READABLE, NO_SETTINGS, NOT_WRITTEN }

    /** @param name the profile's name, also when it was not imported */
    public record Imported(Import state, String name) {
    }

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _-]{1,40}");
    /** Names Windows keeps for devices. */
    private static final Pattern DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])");
    /** 0.21.0: the table about the file itself. A library before 0.21.0 ignores it. */
    private static final String HEADER = "profile";
    private static final int FORMAT = 1;
    private static final List<Preset> ABOVE_POTATO = List.of(Preset.LOW, Preset.MEDIUM, Preset.HIGH);
    /** Mod, then preset, then option path to value. */
    private static volatile Map<String, Map<Preset, Map<String, Object>>> presets = Map.of();
    private static boolean warnedLock;
    /** 0.18.0 (MIXOPT-004): a profile file larger than this is not one of ours. */
    private static final long MAX_BYTES = 2L << 20;
    /** 0.24.0 (LB-19): a mod's settings are at most a table in a table. */
    private static final int MAX_DEPTH = 16;

    private Profiles() {
    }

    // ---- presets ----

    /** Resource reload: reads every mod's preset files. A mod without Low, Medium and High has no preset row. */
    public static void reload(ResourceManager manager) {
        Map<String, Map<Preset, Map<String, Object>>> loaded = new LinkedHashMap<>();
        for (AtmosConfig config : AtmosConfig.ordered()) {
            Map<Preset, Map<String, Object>> files = new EnumMap<>(Preset.class);
            for (Preset preset : Preset.values()) {
                if (preset == Preset.CUSTOM) {
                    continue;
                }
                Map<String, Object> values = readPreset(manager, new ResourceLocation(config.modId(),
                        "profiles/" + preset.name().toLowerCase(Locale.ROOT) + ".json"), config);
                if (values != null) {
                    files.put(preset, values);
                }
            }
            if (files.containsKey(Preset.LOW) && files.containsKey(Preset.MEDIUM) && files.containsKey(Preset.HIGH)) {
                files.putIfAbsent(Preset.POTATO, files.get(Preset.LOW));
                loaded.put(config.modId(), files);
            } else if (!files.isEmpty()) {
                AtmospheraLib.LOGGER.warn("{} ships only the presets {}; Low, Medium and High are needed, so none is used.",
                        config.modId(), files.keySet());
            }
        }
        presets = loaded;
    }

    private static Map<String, Object> readPreset(ResourceManager manager, ResourceLocation id, AtmosConfig config) {
        Optional<Resource> resource = manager.getResource(id);
        if (resource.isEmpty()) {
            return null;
        }
        try (Reader reader = resource.get().openAsReader()) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
                AtmosOption<?> option = config.option(entry.getKey());
                Object typed = option == null ? null : option.fromFile(plain(entry.getValue()));
                if (typed == null) {
                    AtmospheraLib.LOGGER.warn("Preset {}: {} = {} is not a setting of {} or not allowed; skipped.", id,
                            entry.getKey(), entry.getValue(), config.modId());
                } else {
                    out.put(entry.getKey(), typed);
                }
            }
            return out;
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Preset {} could not be read: {}", id, e.toString());
            return null;
        }
    }

    private static Object plain(JsonElement element) {
        if (!(element instanceof JsonPrimitive p)) {
            return null;
        }
        if (p.isBoolean()) {
            return p.getAsBoolean();
        }
        if (p.isNumber()) {
            return p.getAsDouble();
        }
        return p.getAsString();
    }

    public static boolean hasPresets(String modId) {
        return presets.containsKey(modId);
    }

    public static boolean anyPresets() {
        return !presets.isEmpty();
    }

    /** A preset's values for a mod, the keys it leaves out at their defaults. */
    private static Map<AtmosOption<?>, Object> values(AtmosConfig config, Preset preset) {
        Map<Preset, Map<String, Object>> files = presets.get(config.modId());
        if (files == null || preset == Preset.CUSTOM) {
            return Map.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        files.forEach((p, v) -> {
            if (p != Preset.POTATO || preset == Preset.POTATO) {
                keys.addAll(v.keySet());
            }
        });
        Map<AtmosOption<?>, Object> out = new LinkedHashMap<>();
        for (String key : keys) {
            AtmosOption<?> option = config.option(key);
            Object value = files.get(preset).get(key);
            out.put(option, value != null ? value : option.fromFile(option.defaultFileValue()));
        }
        return out;
    }

    /** The preset a mod's settings match, or CUSTOM. */
    public static Preset current(AtmosConfig config) {
        // Potato first where it asks for more than Low does: Low's own keys can match there too.
        if (matches(config, Preset.POTATO) && !(matches(config, Preset.LOW) && potatoOnly(config).isEmpty())) {
            return Preset.POTATO;
        }
        for (Preset preset : ABOVE_POTATO) {
            if (matches(config, preset)) {
                return preset;
            }
        }
        return Preset.CUSTOM;
    }

    private static boolean matches(AtmosConfig config, Preset preset) {
        Map<AtmosOption<?>, Object> values = values(config, preset);
        return !values.isEmpty() && values.entrySet().stream().allMatch(e -> Objects.equals(e.getKey().get(), e.getValue()));
    }

    /** The options only a mod's Potato file names. */
    private static List<AtmosOption<?>> potatoOnly(AtmosConfig config) {
        Map<AtmosOption<?>, Object> others = values(config, Preset.LOW);
        return values(config, Preset.POTATO).keySet().stream().<AtmosOption<?>>map(o -> o).filter(o -> !others.containsKey(o)).toList();
    }

    /** The preset every mod with presets matches, or CUSTOM. */
    public static Preset currentFamily() {
        List<AtmosConfig> mods = AtmosConfig.ordered().stream().filter(c -> hasPresets(c.modId())).toList();
        if (mods.isEmpty()) {
            return Preset.CUSTOM;
        }
        // A mod whose Potato is its Low counts for both, so the mods are asked about one preset at a time.
        if (mods.stream().allMatch(c -> matches(c, Preset.POTATO)) && mods.stream().anyMatch(c -> current(c) == Preset.POTATO)) {
            return Preset.POTATO;
        }
        for (Preset preset : ABOVE_POTATO) {
            if (mods.stream().allMatch(c -> matches(c, preset))) {
                return preset;
            }
        }
        return Preset.CUSTOM;
    }

    /** Sets a mod's options to a preset (CUSTOM changes nothing). The caller saves and applies. */
    public static int apply(AtmosConfig config, Preset preset) {
        int changed = 0;
        if (preset != Preset.CUSTOM && preset != Preset.POTATO && current(config) == Preset.POTATO) {
            for (AtmosOption<?> option : potatoOnly(config)) {
                changed += option.setIfChanged(option.fromFile(option.defaultFileValue())) ? 1 : 0;
            }
        }
        for (Map.Entry<AtmosOption<?>, Object> e : values(config, preset).entrySet()) {
            changed += e.getKey().setIfChanged(e.getValue()) ? 1 : 0;
        }
        return changed;
    }

    /** {@link #apply} for every mod that has presets. */
    public static int applyFamily(Preset preset) {
        int changed = 0;
        for (AtmosConfig config : AtmosConfig.ordered()) {
            changed += apply(config, preset);
        }
        return changed;
    }

    // ---- custom profiles ----

    /** {@code config/Atmosphera/profiles/}, created if missing. */
    public static Path folder() {
        Path dir = AtmosPaths.configDir().resolve("profiles");
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            AtmospheraLib.LOGGER.warn("Could not create {}: {}", dir, e.toString());
        }
        return dir;
    }

    /** The custom profiles on disk now, by name. */
    public static List<String> list() {
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.list(folder())) {
            files.filter(Files::isRegularFile).map(p -> p.getFileName().toString())
                    .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".toml")).map(n -> n.substring(0, n.length() - 5))
                    .sorted(String.CASE_INSENSITIVE_ORDER).forEach(names::add);
        } catch (IOException e) {
            AtmospheraLib.LOGGER.warn("Could not list the profiles: {}", e.toString());
        }
        return names;
    }

    /** Letters, digits, spaces, _ and -, up to 40, and not a preset's name or one Windows keeps for itself (0.21.0). */
    public static boolean validName(String name) {
        return NAME.matcher(name).matches() && !name.isBlank() && name.equals(name.trim()) && preset(name) == null
                && !DEVICE.matcher(name).matches();
    }

    /** 0.21.0: a valid name as close as can be to a file's ("Sunset (1)" gives "Sunset 1"). */
    static String cleanName(String text) {
        String name = text.replaceAll("[^A-Za-z0-9 _-]+", " ").replaceAll(" {2,}", " ").trim();
        name = name.length() > 32 ? name.substring(0, 32).trim() : name;
        if (validName(name)) {
            return name;
        }
        return name.isEmpty() ? "Imported" : name + " profile";
    }

    /** The name of the profile on disk that differs from this one only in upper and lower case, or null. */
    private static String existing(String name) {
        return list().stream().filter(n -> n.equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    private static Preset preset(String name) {
        for (Preset preset : Preset.values()) {
            if (preset.name().equalsIgnoreCase(name)) {
                return preset;
            }
        }
        return null;
    }

    /** Profiles hold the mods' settings; the library's own (mod switches, lock, diagnostics) and debug options stay out. */
    private static boolean saved(AtmosConfig config, AtmosOption<?> option) {
        String key = option.path.substring(option.path.lastIndexOf('.') + 1);
        return !AtmospheraLib.MOD_ID.equals(config.modId()) && !option.path.contains("debug") && !key.startsWith("dump_");
    }

    /** Writes every mod's current settings to a profile, replacing a file of that name. */
    public static boolean save(String name) {
        if (!validName(name)) {
            return false;
        }
        try {
            AtmosPaths.write(folder().resolve(name + ".toml"), currentText()); // 0.21.0: whole, or the old file stays
            AtmospheraLib.LOGGER.info("[Atmosphera] Profile {} saved.", name);
            setActive(name);
            return true;
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be saved: {}", name, e.toString());
            return false;
        }
    }

    /** The current settings as a profile's text. */
    private static String currentText() {
        CommentedConfig root = TomlFormat.newConfig(LinkedHashMap::new);
        root.set(List.of(HEADER, "format"), FORMAT);
        root.setComment(List.of(HEADER), " Atmosphera settings profile. Drop this file on the Custom profiles screen to import it.");
        for (AtmosConfig config : AtmosConfig.ordered()) {
            if (ModList.get() != null) { // null in unit tests
                ModList.get().getModContainerById(config.modId())
                        .ifPresent(c -> root.set(List.of(HEADER, config.modId()), c.getModInfo().getVersion().toString()));
            }
        }
        for (AtmosConfig config : AtmosConfig.ordered()) {
            for (AtmosOption<?> option : config.options()) {
                if (saved(config, option)) {
                    List<String> path = new ArrayList<>(List.of(config.modId()));
                    path.addAll(List.of(option.path.split("\\.")));
                    root.set(path, option.fileValue());
                }
            }
        }
        return TomlFormat.instance().createWriter().writeToString(root);
    }

    /** A profile's text, or null when there is none or it is too large. */
    private static String read(String name) throws IOException {
        Path folder = folder();
        Path file = folder.resolve(name + ".toml"); // throws for a name the system does not take (0.18.0)
        if (!Files.isRegularFile(file) || !file.getParent().equals(folder)) {
            return null;
        }
        if (Files.size(file) > MAX_BYTES) {
            AtmospheraLib.LOGGER.warn("Profile {} is larger than {} KB; not read.", name, MAX_BYTES / 1024);
            return null;
        }
        return decode(Files.readAllBytes(file));
    }

    /** UTF-8, also with the mark some editors put first (0.21.0); anything else throws. */
    private static String decode(byte[] bytes) throws IOException {
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private static Config parse(String text) {
        return TomlFormat.instance().createParser().parse(text);
    }

    private static Config open(String name) {
        try {
            String text = read(name);
            Config root = text == null ? null : parse(text);
            if (root != null && deep(root, MAX_DEPTH)) { // 0.24.0: a table in a table for each level, further down than the stack goes
                throw new IOException("tables nested more than " + MAX_DEPTH + " deep");
            }
            return root;
        } catch (IOException | RuntimeException | StackOverflowError e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be read: {}", name, e.toString());
            return null;
        }
    }

    /** Sets every setting a custom profile holds, or null when it cannot be read. The caller saves and applies. */
    public static Result load(String name) {
        Result result = load(name, true);
        if (result != null) {
            setActive(name);
        }
        return result;
    }

    private static Result load(String name, boolean fillDefaults) {
        Config root = open(name);
        if (root == null) {
            return null;
        }
        int changed = 0;
        int skipped = 0;
        int defaulted = 0;
        for (AtmosConfig config : AtmosConfig.ordered()) {
            Object section = root.get(List.of(config.modId()));
            if (!(section instanceof UnmodifiableConfig table)) {
                continue;
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flatten("", table, flat);
            for (AtmosOption<?> option : config.options()) {
                if (fillDefaults && saved(config, option) && !flat.containsKey(option.path)) {
                    defaulted++;
                    changed += option.setIfChanged(option.fromFile(option.defaultFileValue())) ? 1 : 0;
                }
            }
            for (Map.Entry<String, Object> e : flat.entrySet()) {
                AtmosOption<?> option = config.option(e.getKey());
                if (option != null && !saved(config, option)) {
                    continue; // from a library that still saved it
                }
                Object typed = option == null ? null : option.fromFile(e.getValue());
                if (typed == null) {
                    skipped++;
                    AtmospheraLib.LOGGER.warn("Profile {}: {}.{} = {} is unknown or not allowed; skipped.", name, config.modId(),
                            e.getKey(), e.getValue());
                } else {
                    changed += option.setIfChanged(typed) ? 1 : 0;
                }
            }
        }
        return new Result(changed, skipped, defaulted);
    }

    /** 0.21.0: whether the settings are what loading this profile would give. */
    static boolean matches(String name) {
        Config root = open(name);
        if (root == null) {
            return false;
        }
        for (AtmosConfig config : AtmosConfig.ordered()) {
            if (!(root.get(List.of(config.modId())) instanceof UnmodifiableConfig table)) {
                continue;
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flatten("", table, flat);
            for (AtmosOption<?> option : config.options()) {
                if (!saved(config, option)) {
                    continue;
                }
                Object typed = flat.containsKey(option.path) ? option.fromFile(flat.get(option.path))
                        : option.fromFile(option.defaultFileValue());
                if (typed != null && !typed.equals(option.get())) { // a value that is refused stays as it is
                    return false;
                }
            }
        }
        return true;
    }

    /** 0.21.0: the profile saved or loaded last, or "" (also when its file has gone). */
    public static String active() {
        String name = HomeOptions.activeProfile == null ? "" : HomeOptions.activeProfile.get();
        return name.isEmpty() || existing(name) == null ? "" : name;
    }

    private static void setActive(String name) {
        if (HomeOptions.activeProfile != null) {
            HomeOptions.activeProfile.setIfChanged(name);
        }
    }

    // ---- 0.21.0: import, export, rename, delete ----

    /**
     * Copies a file into the profile folder under its own name (cleaned, see {@link #cleanName}). Nothing is applied. A file
     * that is no profile, a folder or a link is refused; {@code replace}: over a profile of that name.
     */
    public static Imported importFile(Path source, boolean replace) {
        Path last = source.getFileName();
        String name = last == null ? "" : last.toString();
        boolean toml = name.toLowerCase(Locale.ROOT).endsWith(".toml");
        name = cleanName(toml ? name.substring(0, name.length() - 5) : name);
        if (locked()) {
            return new Imported(Import.LOCKED, name);
        }
        try {
            if (!toml || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                return new Imported(Import.NOT_A_FILE, name);
            }
            if (Files.size(source) > MAX_BYTES) {
                return new Imported(Import.TOO_LARGE, name);
            }
            Path folder = folder();
            Path parent = source.toAbsolutePath().getParent();
            if (parent != null && Files.isSameFile(parent, folder) && last.toString().equals(name + ".toml")) {
                return new Imported(holdsSettings(decode(Files.readAllBytes(source))), name); // it is one already
            }
            return importText(decode(Files.readAllBytes(source)), name, replace);
        } catch (IOException | RuntimeException | StackOverflowError e) {
            AtmospheraLib.LOGGER.warn("{} could not be imported: {}", source, e.toString());
            return new Imported(Import.NOT_READABLE, name);
        }
    }

    /** {@link #importFile} for a profile's text, for example from the clipboard. */
    public static Imported importText(String text, String wanted, boolean replace) {
        String name = cleanName(wanted);
        if (locked()) {
            return new Imported(Import.LOCKED, name);
        }
        // 0.24.0: in bytes, as the file is measured, or a text with many accents was imported and then not read
        if (text.length() > MAX_BYTES || text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return new Imported(Import.TOO_LARGE, name);
        }
        Import state = holdsSettings(text);
        String there = existing(name);
        if (state != Import.DONE) {
            return new Imported(state, name);
        }
        if (there != null && !replace) {
            return new Imported(Import.EXISTS, there);
        }
        name = there != null ? there : name;
        try {
            AtmosPaths.write(folder().resolve(name + ".toml"), text);
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be written: {}", name, e.toString());
            return new Imported(Import.NOT_WRITTEN, name);
        }
        AtmospheraLib.LOGGER.info("[Atmosphera] Profile {} imported.", name);
        return new Imported(Import.DONE, name);
    }

    /** DONE for a text with a table of at least one family mod, installed or not. */
    private static Import holdsSettings(String text) {
        try {
            Config root = parse(text);
            if (deep(root, MAX_DEPTH)) {
                return Import.NOT_READABLE;
            }
            boolean any = com.solarbiscuit.atmosphera.lib.feature.AtmosModules.FAMILY.stream()
                    .anyMatch(id -> root.get(List.of(id)) instanceof UnmodifiableConfig);
            return any ? Import.DONE : Import.NO_SETTINGS;
        } catch (RuntimeException | StackOverflowError e) {
            return Import.NOT_READABLE;
        }
    }

    /** A profile's text as it is on disk, to share it, or null. */
    public static String export(String name) {
        try {
            return read(name);
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be read: {}", name, e.toString());
            return null;
        }
    }

    /** False when the new name is not allowed or taken, or the file could not be moved. */
    public static boolean rename(String from, String to) {
        String there = existing(to);
        if (locked() || !validName(to) || from.equals(to) || there != null && !there.equals(from)) {
            return false;
        }
        try {
            Path folder = folder();
            Path file = folder.resolve(from + ".toml");
            Path between = folder.resolve(to + ".toml.tmp"); // on Windows a move that only changes the case does nothing
            Files.move(file, between, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(between, folder.resolve(to + ".toml"));
            } catch (IOException e) {
                Files.move(between, file);
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be renamed to {}: {}", from, to, e.toString());
            return false;
        }
        if (from.equalsIgnoreCase(HomeOptions.activeProfile.get())) {
            setActive(to);
        }
        return true;
    }

    public static boolean delete(String name) {
        if (locked() || !name.equals(existing(name))) {
            return false;
        }
        try {
            Files.delete(folder().resolve(name + ".toml"));
        } catch (IOException | RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be deleted: {}", name, e.toString());
            return false;
        }
        if (name.equalsIgnoreCase(HomeOptions.activeProfile.get())) {
            setActive("");
        }
        return true;
    }

    /** Whether there are tables more than {@code left} levels down. */
    static boolean deep(UnmodifiableConfig table, int left) {
        for (UnmodifiableConfig.Entry entry : table.entrySet()) {
            if (entry.getValue() instanceof UnmodifiableConfig inner && (left <= 0 || deep(inner, left - 1))) {
                return true;
            }
        }
        return false;
    }

    private static void flatten(String prefix, UnmodifiableConfig table, Map<String, Object> out) {
        for (UnmodifiableConfig.Entry entry : table.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof UnmodifiableConfig inner) {
                flatten(prefix + entry.getKey() + ".", inner, out);
            } else {
                out.put(prefix + entry.getKey(), value);
            }
        }
    }

    // ---- lock ----

    /** True while a modpack holds the settings: the screens are read-only. */
    public static boolean locked() {
        try {
            return HomeOptions.locked != null && HomeOptions.locked.get();
        } catch (IllegalStateException configNotLoaded) {
            return false;
        }
    }

    /** While locked, puts the locked profile's values back. Returns true when something changed (and must be saved). */
    static boolean enforceLock() {
        String name = locked() ? HomeOptions.lockedProfile.get().trim() : "";
        if (name.isEmpty()) {
            return false;
        }
        Preset preset = preset(name);
        if (preset != null) {
            return anyPresets() && applyFamily(preset) > 0;
        }
        Result result = load(name, false); // a modpack's file may name only the settings it wants held
        if (result == null && !warnedLock) {
            warnedLock = true;
            AtmospheraLib.LOGGER.warn("The locked Atmosphera profile '{}' was not found in {}; the settings stay as they are.",
                    name, folder());
        }
        return result != null && result.changed() > 0;
    }

    /** A preset's name in normal case. */
    static String title(Preset preset) {
        return AtmosConfig.normalCase(preset.name());
    }
}
