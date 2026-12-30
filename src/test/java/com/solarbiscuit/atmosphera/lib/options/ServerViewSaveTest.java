package com.solarbiscuit.atmosphera.lib.options;

import com.electronwill.nightconfig.toml.TomlFormat;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.24.0 (LB-19): a server setting that could not be saved is tried again by the next save. */
class ServerViewSaveTest {
    @Test
    void aFailedSaveIsTriedAgain() throws Exception {
        FamilyBoot.boot();
        Method save = AtmosConfig.class.getDeclaredMethod("saveDirty");
        save.setAccessible(true);
        Field dirty = AtmosConfig.class.getDeclaredField("dirty");
        dirty.setAccessible(true);
        Field views = AtmosConfig.class.getDeclaredField("SERVER_VIEWS");
        views.setAccessible(true);
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        ForgeConfigSpec.BooleanValue value = builder.define("x", true);
        ForgeConfigSpec spec = builder.build();
        AtmosConfig view = AtmosConfig.serverView("save_test", "Test");
        try {
            view.wrapToggle(value, "x", "X", "");
            view.markDirty();
            save.invoke(null); // no file behind the spec yet: Forge throws
            assertTrue(dirty.getBoolean(view));
            var config = TomlFormat.newConfig();
            spec.correct(config);
            spec.acceptConfig(config);
            save.invoke(null);
            assertFalse(dirty.getBoolean(view));
        } finally {
            ((List<?>) views.get(null)).remove(view);
        }
    }
}
