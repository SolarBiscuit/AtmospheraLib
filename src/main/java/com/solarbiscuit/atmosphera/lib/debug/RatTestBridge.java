package com.solarbiscuit.atmosphera.lib.debug;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.compat.OverlapGuard;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.options.AtmosReload;
import com.solarbiscuit.atmosphera.lib.options.ProfileOps;
import com.solarbiscuit.atmosphera.lib.shader.ShaderPatcher;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import com.solarbiscuit.atmosphera.lib.world.SkySource;
import com.solarbiscuit.atmosphera.lib.world.SunLook;
import com.solarbiscuit.atmosphera.lib.world.SunSource;
import net.minecraftforge.fml.InterModComms;
import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;

import java.util.Map;
import java.util.function.Function;

/**
 * 0.20.1: what the family knows about itself, as ops {@code atmospheralib:*} of RatTest Driver, so a test can check a
 * value instead of reading the log. Only messages to that mod; without it nobody reads them and nothing here runs.
 */
public final class RatTestBridge {
    private RatTestBridge() {
    }

    public static void send(InterModEnqueueEvent event) {
        op("status", 10_000, "features on, features off with the reason, shader pack, patch problem; lines: true adds the text of /atmosphera status",
                RatTestBridge::status);
        op("gpu", 10_000, "GPU ms per frame and section, average of the last 10 s window; enabled: true/false switches the timers",
                RatTestBridge::gpu);
        op("sun", 10_000, "the drawn sun: style, by which mod, direction, disc radius (degrees), its light, glare and color", args -> sun());
        op("memory", 10_000, "live GL objects by type and owner, and texture memory", args -> memory());
        op("reload", 120_000, "reads every Atmosphera config again; shaders: false leaves the shaders alone", RatTestBridge::reload);
        op("dump_shaders", 10_000, "on: true/false; the patched terrain shaders are written out at the next compile", args -> {
            boolean on = flag(args, "on", true);
            testDump = on;
            ShaderPatcher.setDumpShaders(on);
            JsonObject out = new JsonObject();
            out.addProperty("on", on);
            return out;
        });
        // 0.24.5
        op("state_reads", 10_000, "driver: true asks the driver for the vertex array and stencil test at every state save, as before 0.24.5; false predicts them", args -> {
            com.solarbiscuit.atmosphera.lib.gpu.KnownState.askDriver = flag(args, "driver", com.solarbiscuit.atmosphera.lib.gpu.KnownState.askDriver);
            JsonObject out = new JsonObject();
            out.addProperty("driver", com.solarbiscuit.atmosphera.lib.gpu.KnownState.askDriver);
            out.addProperty("state", com.solarbiscuit.atmosphera.lib.gpu.KnownState.describe());
            return out;
        });
        // 0.21.0
        op("setting", 30_000, "mod, key (section.key): a setting's value and default; value: sets it as the settings screen does",
                ProfileOps::setting);
        op("profiles", 30_000, "the presets now, the custom profiles, the active one and if it was changed; preset, save or load: a name",
                ProfileOps::profiles);
    }

    /** 0.21.0: what a test switched wins over the option, which is applied again with every refresh and undid it (0.20.1). */
    private static volatile Boolean testTimers;
    private static volatile Boolean testDump;

    public static boolean timers(boolean option) {
        Boolean test = testTimers;
        return test == null ? option : test;
    }

    public static boolean dump(boolean option) {
        Boolean test = testDump;
        return test == null ? option : test;
    }

    private static void op(String name, int timeoutMs, String help, Function<JsonObject, JsonObject> handler) {
        InterModComms.sendTo("rattest", "register_op",
                () -> Map.of("name", name, "timeout_ms", timeoutMs, "help", help, "handler", handler));
    }

    private static boolean flag(JsonObject args, String name, boolean fallback) {
        JsonElement value = args.get(name);
        if (value == null) {
            return fallback;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(name + " must be true or false");
        }
        return value.getAsBoolean();
    }

    private static JsonObject status(JsonObject args) {
        AtmosState state = AtmosState.current();
        OverlapGuard.Environment env = state.env();
        JsonArray on = new JsonArray();
        JsonObject off = new JsonObject();
        for (AtmosFeature feature : FeatureRegistry.all()) {
            String reason = state.reason(feature);
            if (reason == null) {
                on.add(feature.id());
            } else {
                off.addProperty(feature.id(), reason);
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("version", AtmospheraLib.version());
        out.addProperty("pack", env != null && env.pack().active() ? env.pack().name() : null);
        out.addProperty("patching", ShaderPatcher.isPatching());
        out.addProperty("patch_problem", ShaderPatcher.anchorProblem());
        out.add("on", on);
        out.add("off", off);
        if (flag(args, "lines", false)) {
            JsonArray lines = new JsonArray();
            StatusCommand.lines().forEach(lines::add);
            out.add("lines", lines);
        }
        return out;
    }

    private static JsonObject gpu(JsonObject args) {
        if (args.has("enabled")) {
            testTimers = flag(args, "enabled", true);
            GpuTimers.setEnabled(testTimers);
        }
        JsonObject sections = new JsonObject();
        GpuTimers.lastAverages().forEach(sections::addProperty);
        JsonObject out = new JsonObject();
        out.addProperty("enabled", GpuTimers.isEnabled());
        out.add("ms", sections);
        return out;
    }

    private static JsonObject sun() {
        JsonObject out = new JsonObject();
        out.addProperty("style", SunLook.style().name());
        out.addProperty("drawn_by", SunLook.drawnBy(AtmosClient.frame()));
        out.addProperty("height_deg", Math.toDegrees(Math.asin(SunSource.dirY())));
        out.addProperty("azimuth_yaw", Math.toDegrees(Math.atan2(-SunSource.dirX(), SunSource.dirZ())));
        out.addProperty("radius_deg", Math.toDegrees(SkySource.sunRadius()));
        out.addProperty("core", SunLook.core());
        out.addProperty("glare", SunLook.glare());
        out.addProperty("tint", String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", SunLook.tint(0), SunLook.tint(1), SunLook.tint(2)));
        out.addProperty("skybox", SunSource.fromSkybox());
        return out;
    }

    private static JsonObject memory() {
        JsonObject types = new JsonObject();
        JsonObject owners = new JsonObject();
        int objects = 0;
        for (Map.Entry<GpuResources.Type, Integer> e : GpuResources.counts().entrySet()) {
            types.addProperty(e.getKey().name().toLowerCase(java.util.Locale.ROOT), e.getValue());
            objects += e.getValue();
        }
        GpuResources.byOwner().forEach(owners::addProperty);
        JsonObject out = new JsonObject();
        out.addProperty("gl_objects", objects);
        out.addProperty("texture_mb", GpuResources.totalTextureBytes() / 1048576.0);
        out.add("types", types);
        out.add("owners", owners);
        return out;
    }

    private static JsonObject reload(JsonObject args) {
        AtmosReload.Summary s = AtmosReload.reload(flag(args, "shaders", true));
        JsonArray changed = new JsonArray();
        s.changedPaths().forEach(changed::add);
        JsonObject out = new JsonObject();
        out.addProperty("configs", s.configs());
        out.add("changed", changed);
        out.addProperty("hooks", s.hooks());
        out.addProperty("shaders", s.shaders());
        out.addProperty("ms", s.micros() / 1000.0);
        return out;
    }
}
