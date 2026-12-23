package com.solarbiscuit.atmosphera.lib.feature;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import net.minecraftforge.common.MinecraftForge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Whole-mod switches of the Atmosphera family (0.15.0, "Atmosphera Home"): {@code [modules]} in
 * {@code atmospheralib-client.toml}, one boolean per mod. A mod that is off has none of its features enabled
 * ({@link AtmosFeature#isEnabled}), so its shader code, mesh bits, passes and scene copies go the way a feature switch
 * takes them; {@link ModuleToggled} tells the mod to free the rest. Mixins stay loaded. Live, no restart. Client side:
 * what a mod does on a server is not switched here.
 */
public final class AtmosModules {
    /** The family, in display order. The library itself cannot be switched off (the others need it). */
    public static final List<String> FAMILY = List.of("atmosphera", "gale", "lumis", "stratos", "torrente");

    private static final Map<String, AtmosOption<Boolean>> SWITCHES = new LinkedHashMap<>();
    private static volatile Set<String> off = Set.of();

    private AtmosModules() {
    }

    /** The library's config declares the switches. Mod construction. */
    public static synchronized void register(String modId, AtmosOption<Boolean> option) {
        if (modId == null || option == null) {
            throw new IllegalArgumentException("A mod switch needs a mod id and an option");
        }
        SWITCHES.put(modId, option);
    }

    /** Whether a mod is switched on; true for anything that is not a family mod. Any thread, one volatile read. */
    public static boolean enabled(String modId) {
        return modId == null || !off.contains(modId);
    }

    /**
     * Reads the switches (from {@code AtmosState.refresh}, before the features are looked at) and returns the mods that
     * changed. Render thread.
     */
    public static synchronized List<String> update() {
        Set<String> now = new HashSet<>();
        for (Map.Entry<String, AtmosOption<Boolean>> entry : SWITCHES.entrySet()) {
            try {
                if (!entry.getValue().get()) {
                    now.add(entry.getKey());
                }
            } catch (IllegalStateException configNotLoaded) {
                return List.of();
            }
        }
        Set<String> before = off;
        if (now.equals(before)) {
            return List.of();
        }
        off = Set.copyOf(now);
        List<String> changed = new ArrayList<>();
        for (String modId : SWITCHES.keySet()) {
            if (now.contains(modId) != before.contains(modId)) {
                changed.add(modId);
            }
        }
        return changed;
    }

    /** Posts {@link ModuleToggled} for the mods {@link #update} returned, after the new state is published. */
    public static void fire(List<String> changed) {
        for (String modId : changed) {
            boolean on = enabled(modId);
            AtmospheraLib.LOGGER.info("[Atmosphera] {} switched {} (Atmosphera Home).", modId, on ? "on" : "off");
            try {
                MinecraftForge.EVENT_BUS.post(new ModuleToggled(modId, on));
            } catch (RuntimeException e) {
                AtmospheraLib.LOGGER.error("A listener of {}'s switch failed", modId, e);
            }
        }
    }
}
