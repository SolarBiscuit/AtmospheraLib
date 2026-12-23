package com.solarbiscuit.atmosphera.lib.options;

import com.solarbiscuit.atmosphera.lib.mixin.sodium.ReesesScreenAccessor;
import me.jellysquid.mods.sodium.client.gui.reesesoptions.client.gui.SodiumVideoOptionsScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 0.18.0 (MIXOPT-001): Xenon's Reese's-style options screen, which other Embeddium builds do not have. Everything that names
 * its class is in {@link Present}, loaded only when the screen is there: the options pages work without it.
 */
final class ReesesScreen {
    private static final boolean PRESENT = present();

    private ReesesScreen() {
    }

    private static boolean present() {
        try {
            Class.forName("me.jellysquid.mods.sodium.client.gui.reesesoptions.client.gui.SodiumVideoOptionsScreen", false,
                    ReesesScreen.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    static boolean isPresent() {
        return PRESENT;
    }

    /** The search text while {@code screen} is this screen, else null. */
    static String search(Screen screen) {
        return PRESENT ? Present.search(screen) : null;
    }

    /** Lays the pages out again if {@code screen} is this screen. */
    static void rebuild(Screen screen) {
        if (PRESENT) {
            Present.rebuild(screen);
        }
    }

    /** Dev: a new screen that opens on {@code tab} (null: the last one). Only when {@link #isPresent}. */
    static Screen open(Component tab) {
        return Present.open(tab);
    }

    private static final class Present {
        static String search(Screen screen) {
            return screen instanceof SodiumVideoOptionsScreen ? ReesesScreenAccessor.atmos$lastSearch().get() : null;
        }

        static void rebuild(Screen screen) {
            if (screen instanceof SodiumVideoOptionsScreen options) {
                options.rebuildUI();
            }
        }

        static Screen open(Component tab) {
            if (tab != null) {
                ReesesScreenAccessor.atmos$selectedTab().set(tab);
            }
            return new SodiumVideoOptionsScreen(null);
        }
    }
}
