package com.solarbiscuit.atmosphera.lib.options;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** 0.21.0: settings and profiles for tests; {@link com.solarbiscuit.atmosphera.lib.debug.RatTestBridge} registers them. */
public final class ProfileOps {
    private static final Gson GSON = new Gson();

    private ProfileOps() {
    }

    /** One setting, set first when a value is given. */
    public static JsonObject setting(JsonObject args) {
        String mod = text(args, "mod");
        String key = text(args, "key");
        AtmosConfig config = AtmosConfig.all().stream().filter(c -> c.modId().equals(mod)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no Atmosphera settings of a mod " + mod));
        AtmosOption<?> option = config.option(key);
        if (option == null) {
            throw new IllegalArgumentException(mod + " has no setting " + key);
        }
        JsonObject out = new JsonObject();
        out.add("old", GSON.toJsonTree(option.fileValue()));
        if (args.has("value")) {
            Object typed = args.get("value") instanceof JsonPrimitive p ? option.fromFile(p.isBoolean() ? (Object) p.getAsBoolean()
                    : p.isNumber() ? (Object) p.getAsDouble() : p.getAsString()) : null;
            if (typed == null) {
                throw new IllegalArgumentException(key + " does not take " + args.get("value"));
            }
            if (Profiles.locked()) {
                throw new IllegalArgumentException("the settings are locked by the modpack");
            }
            option.setIfChanged(typed);
            AtmosConfig.saveAndApply();
        }
        out.add("value", GSON.toJsonTree(option.fileValue()));
        out.add("default", GSON.toJsonTree(option.defaultFileValue()));
        return out;
    }

    public static JsonObject profiles(JsonObject args) {
        JsonObject out = new JsonObject();
        if (args.has("preset") && !Profiles.locked()) {
            out.addProperty("changed", Profiles.applyFamily(Profiles.Preset.valueOf(text(args, "preset").toUpperCase(java.util.Locale.ROOT))));
            AtmosConfig.saveAndApply();
        }
        if (args.has("save")) {
            out.addProperty("saved", Profiles.save(text(args, "save")));
            AtmosConfig.saveAndApply();
        }
        if (args.has("load")) {
            Profiles.Result result = Profiles.load(text(args, "load"));
            if (result == null) {
                throw new IllegalArgumentException("no such profile, or it cannot be read");
            }
            AtmosConfig.saveAndApply();
            out.addProperty("changed", result.changed());
            out.addProperty("skipped", result.skipped());
            out.addProperty("defaulted", result.defaulted());
        }
        JsonObject presets = new JsonObject();
        AtmosConfig.ordered().stream().filter(c -> Profiles.hasPresets(c.modId()))
                .forEach(c -> presets.addProperty(c.modId(), Profiles.current(c).name()));
        JsonArray names = new JsonArray();
        Profiles.list().forEach(names::add);
        String active = Profiles.active();
        out.addProperty("preset", Profiles.currentFamily().name());
        out.add("presets", presets);
        out.add("names", names);
        out.addProperty("active", active);
        out.addProperty("active_changed", !active.isEmpty() && !Profiles.matches(active));
        out.addProperty("locked", Profiles.locked());
        out.addProperty("folder", Profiles.folder().toString());
        return out;
    }

    private static String text(JsonObject args, String name) {
        if (!args.has(name) || !args.get(name).isJsonPrimitive()) {
            throw new IllegalArgumentException(name + " (a string) is required");
        }
        return args.get(name).getAsString();
    }
}
