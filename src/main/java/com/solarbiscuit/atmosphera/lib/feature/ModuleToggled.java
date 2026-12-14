package com.solarbiscuit.atmosphera.lib.feature;

import net.minecraftforge.eventbus.api.Event;

/**
 * A whole Atmosphera mod was switched on or off (0.15.0, {@link AtmosModules}), posted on Forge's event bus on the render
 * thread after the change took effect: the mod's features are already active or inactive. A mod frees the GPU objects
 * and puts back the vanilla state its features do not undo by themselves.
 */
public final class ModuleToggled extends Event {
    private final String modId;
    private final boolean enabled;

    public ModuleToggled(String modId, boolean enabled) {
        this.modId = modId;
        this.enabled = enabled;
    }

    public String modId() {
        return modId;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean is(String id) {
        return modId.equals(id);
    }
}
