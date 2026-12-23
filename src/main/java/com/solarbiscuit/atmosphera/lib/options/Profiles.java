package com.solarbiscuit.atmosphera.lib.options;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.FileNotFoundAction;
import com.electronwill.nightconfig.core.io.WritingMode;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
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
 *   (styles, colours, strengths) is left alone. Settings that match no preset are "Custom".</li>
 *   <li><b>Custom profiles</b>: {@code config/Atmosphera/profiles/<name>.toml}, every setting of every mod, a table per
 *   mod. Files may be added or edited while the game runs; a value that is unknown or out of range is skipped.</li>
 *   <li><b>Lock</b> ({@code [profiles] locked, locked_profile}): for modpacks. The profile's values are put back on
 *   every save, file edit and start, and the settings screens are read-only.</li>
 * </ul>
 * Applying goes through the options, so it costs and behaves like the same edits made by hand. Render thread.
 */
public final class Profiles {
    public enum Preset { LOW, MEDIUM, HIGH, CUSTOM }

    /** What applying a profile did. */
    public record Result(int changed, int skipped) {
    }

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _-]{1,40}");
    /** Mod, then preset, then option path to value. */
    private static volatile Map<String, Map<Preset, Map<String, Object>>> presets = Map.of();
    private static boolean warnedLock;
    /** 0.18.0 (MIXOPT-004): a profile file larger than this is not one of ours. */
    private static final long MAX_BYTES = 2L << 20;

    private Profiles() {
    }

    // ---- presets ----

    /** Resource reload: reads every mod's preset files. A mod without all three has no preset row. */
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
            if (files.size() == 3) {
                loaded.put(config.modId(), files);
            } else if (!files.isEmpty()) {
                AtmospheraLib.LOGGER.warn("{} ships only {} of its three presets; they are not used.", config.modId(), files.size());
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
        files.values().forEach(v -> keys.addAll(v.keySet()));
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
        for (Preset preset : Preset.values()) {
            Map<AtmosOption<?>, Object> values = values(config, preset);
            if (!values.isEmpty() && values.entrySet().stream().allMatch(e -> Objects.equals(e.getKey().get(), e.getValue()))) {
                return preset;
            }
        }
        return Preset.CUSTOM;
    }

    /** The preset every mod with presets matches, or CUSTOM. */
    public static Preset currentFamily() {
        Preset found = null;
        for (AtmosConfig config : AtmosConfig.ordered()) {
            if (hasPresets(config.modId())) {
                Preset preset = current(config);
                if (found != null && found != preset) {
                    return Preset.CUSTOM;
                }
                found = preset;
            }
        }
        return found == null ? Preset.CUSTOM : found;
    }

    /** Sets a mod's options to a preset (CUSTOM changes nothing). The caller saves and applies. */
    public static int apply(AtmosConfig config, Preset preset) {
        int changed = 0;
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

    /** Letters, digits, spaces, _ and -, up to 40, and not a preset's name. */
    public static boolean validName(String name) {
        return NAME.matcher(name).matches() && !name.isBlank() && name.equals(name.trim()) && preset(name) == null;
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
        return !AtmospheraLib.MOD_ID.equals(config.modId()) && !option.path.contains("debug");
    }

    /** Writes every mod's current settings to a profile, replacing a file of that name. */
    public static boolean save(String name) {
        if (!validName(name)) {
            return false;
        }
        CommentedConfig root = TomlFormat.newConfig(LinkedHashMap::new);
        for (AtmosConfig config : AtmosConfig.ordered()) {
            for (AtmosOption<?> option : config.options()) {
                if (saved(config, option)) {
                    List<String> path = new ArrayList<>(List.of(config.modId()));
                    path.addAll(List.of(option.path.split("\\.")));
                    root.set(path, option.fileValue());
                }
            }
        }
        try {
            TomlFormat.instance().createWriter().write(root, folder().resolve(name + ".toml"), WritingMode.REPLACE);
            AtmospheraLib.LOGGER.info("[Atmosphera] Profile {} saved.", name);
            return true;
        } catch (RuntimeException e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be saved: {}", name, e.toString());
            return false;
        }
    }

    /** Sets every setting a custom profile holds, or null when it cannot be read. The caller saves and applies. */
    public static Result load(String name) {
        Config root;
        try {
            Path folder = folder();
            Path file = folder.resolve(name + ".toml"); // throws for a name the system does not take (0.18.0)
            if (!Files.isRegularFile(file) || !file.getParent().equals(folder)) {
                return null;
            }
            if (Files.size(file) > MAX_BYTES) {
                AtmospheraLib.LOGGER.warn("Profile {} is larger than {} KB; not read.", name, MAX_BYTES / 1024);
                return null;
            }
            root = TomlFormat.instance().createParser().parse(file, FileNotFoundAction.THROW_ERROR);
        } catch (IOException | RuntimeException | StackOverflowError e) {
            AtmospheraLib.LOGGER.warn("Profile {} could not be read: {}", name, e.toString());
            return null;
        }
        int changed = 0;
        int skipped = 0;
        for (AtmosConfig config : AtmosConfig.ordered()) {
            Object section = root.get(List.of(config.modId()));
            if (!(section instanceof UnmodifiableConfig table)) {
                continue;
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flatten("", table, flat);
            for (Map.Entry<String, Object> e : flat.entrySet()) {
                AtmosOption<?> option = config.option(e.getKey());
                Object typed = option == null || !saved(config, option) ? null : option.fromFile(e.getValue());
                if (typed == null) {
                    skipped++;
                    AtmospheraLib.LOGGER.warn("Profile {}: {}.{} = {} is unknown or not allowed; skipped.", name, config.modId(),
                            e.getKey(), e.getValue());
                } else {
                    changed += option.setIfChanged(typed) ? 1 : 0;
                }
            }
        }
        return new Result(changed, skipped);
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
        Result result = load(name);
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
