package com.solarbiscuit.atmosphera.lib.compat;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Oculus/Iris state through its public API, by reflection only (Atmosphera never mixes into Oculus):
 * whether a shaderpack is in use, its name, and the option values the user set for it ({@code shaderpacks/<pack>.txt}).
 */
public final class ShaderPackState {
    public record Pack(boolean active, String name, Map<String, String> options) {
        static final Pack NONE = new Pack(false, null, Map.of());
    }

    private static boolean resolved;
    private static Object irisApi;
    private static Method inUse;
    private static Method packName;
    private static Method packsDirectory;

    private ShaderPackState() {
    }

    /** Current pack; cheap enough to call every second. Render thread. */
    public static Pack probe() {
        // Visus ships the id "oculus" too; its own id as well, in case that changes (0.18.0)
        if (!AtmosCompat.isLoaded("oculus") && !AtmosCompat.isLoaded("visus")) {
            return Pack.NONE;
        }
        resolve();
        if (irisApi == null) {
            return Pack.NONE;
        }
        try {
            if (!(boolean) inUse.invoke(irisApi)) {
                return Pack.NONE;
            }
            String name = packName != null ? (String) packName.invoke(null) : null;
            return new Pack(true, name, readOptions(name));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Unknown state: treat as "a pack is active", which keeps Atmosphera's terrain hooks safely off.
            com.solarbiscuit.atmosphera.lib.util.FaultLog.once("Reading the shaderpack state", "a pack is taken to be active", e);
            return new Pack(true, "unknown", Map.of());
        }
    }

    private static synchronized void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            irisApi = api.getMethod("getInstance").invoke(null);
            inUse = api.getMethod("isShaderPackInUse");
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.warn("Oculus is installed but its API was not found ({}).", e.toString());
            return;
        }
        try {
            Class<?> iris = Class.forName("net.irisshaders.iris.Iris");
            packName = iris.getMethod("getCurrentPackName");
            packsDirectory = iris.getMethod("getShaderpacksDirectory");
        } catch (ReflectiveOperationException | LinkageError e) {
            AtmospheraLib.LOGGER.debug("Oculus pack name not available: {}", e.toString());
        }
    }

    // Options of the last read pack, kept until the pack or its file's modification time changes (0.3.22: the
    // probe runs every second while a pack is active and used to re-read and re-parse the file each time).
    private record Cached(String name, long modified, Map<String, String> options) {
    }

    private static volatile Cached cached = new Cached(null, Long.MIN_VALUE, Map.of());

    private static Map<String, String> readOptions(String name) {
        if (name == null || packsDirectory == null) {
            return Map.of();
        }
        try {
            Path directory = ((Path) packsDirectory.invoke(null)).toAbsolutePath().normalize();
            Path file = directory.resolve(name + ".txt").normalize();
            if (!file.startsWith(directory) || !Files.exists(file)) { // 0.18.0 (COMPAT-026): only inside the packs' folder
                return Map.of();
            }
            long modified = Files.getLastModifiedTime(file).toMillis();
            Cached last = cached;
            if (name.equals(last.name()) && modified == last.modified()) {
                return last.options();
            }
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(file)) {
                props.load(reader);
            }
            Map<String, String> options = props.stringPropertyNames().stream()
                    .collect(Collectors.toUnmodifiableMap(k -> k, props::getProperty));
            cached = new Cached(name, modified, options);
            return options;
        } catch (IOException | ReflectiveOperationException | RuntimeException e) {
            com.solarbiscuit.atmosphera.lib.util.FaultLog.once("Reading the shaderpack's options", "its default options are assumed", e);
            return Map.of();
        }
    }
}
