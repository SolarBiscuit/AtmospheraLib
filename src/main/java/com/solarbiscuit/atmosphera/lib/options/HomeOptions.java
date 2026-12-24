package com.solarbiscuit.atmosphera.lib.options;

import com.solarbiscuit.atmosphera.lib.compat.AtmosCompat;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.AtmosModules;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.state.AtmosState;
import net.minecraftforge.fml.ModList;

/** Atmosphera Home's own settings (0.15.0): one switch per family mod, and the profile lock. */
public final class HomeOptions {
    /** The group and TOML section of the whole-mod switches. */
    static final String MODULES = "modules";
    static final String PROFILES = "profiles";

    static AtmosOption<Boolean> locked;
    static AtmosOption<String> lockedProfile;
    /** 0.21.0: the custom profile saved or loaded last; see {@link Profiles#active()}. */
    static AtmosOption<String> activeProfile;

    private HomeOptions() {
    }

    public static void declare(AtmosConfig config) {
        config.section(MODULES, "Mods", "Whole Atmosphera mods, on or off (no restart). A mod that is off leaves its part of "
                + "the picture to vanilla and the other mods.");
        config.keepOpen();
        for (String modId : AtmosModules.FAMILY) {
            String name = AtmosConfig.normalCase(modId);
            config.fileOnly(!AtmosCompat.isLoadedAny(modId));
            AtmosModules.register(modId, config.moduleSwitch(modId, name, "Turns all of " + name + " on or off, at once and "
                    + "without a restart. Its own settings are kept."));
        }
        config.fileOnly(false);
        config.section(PROFILES, "Profiles", "Profiles: presets and saved settings (config/Atmosphera/profiles/).");
        config.fileOnly(true);
        locked = config.toggle("locked", false, ChangeTier.LIVE, "Lock the profile",
                "For modpacks: every Atmosphera setting keeps the values of locked_profile and cannot be changed in game.");
        config.fileOnly(false);
        lockedProfile = config.text("locked_profile", "", ChangeTier.LIVE, "Locked profile",
                "The profile to hold while locked = true: potato, low, medium, high, or the name of a file in "
                        + "config/Atmosphera/profiles/ without .toml. Empty: the settings stay as they are, read-only.");
        activeProfile = config.text("active_profile", "", ChangeTier.LIVE, "Active profile",
                "The custom profile saved or loaded last, for the profiles screen. Changing it here loads nothing.");
    }

    /** "Torrente 0.6.0 (8/8 features)"; "(off)" while switched off. */
    static String moduleText(AtmosOption<Boolean> option) {
        String modId = option.moduleId;
        String version = ModList.get().getModContainerById(modId)
                .map(c -> " " + c.getModInfo().getVersion()).orElse("");
        String name = option.name + version;
        if (!AtmosModules.enabled(modId)) {
            return name + " (off)";
        }
        int total = 0;
        int active = 0;
        for (AtmosFeature feature : FeatureRegistry.all()) {
            if (modId.equals(feature.ownerModId())) {
                total++;
                active += feature.isActive() ? 1 : 0;
            }
        }
        AtmosState state = AtmosState.current();
        boolean pack = state.env() != null && state.env().pack().active() && active < total;
        return name + (total == 0 ? "" : " (" + active + "/" + total + " features" + (pack ? ", shaderpack on)" : ")"));
    }
}
