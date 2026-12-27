package com.solarbiscuit.atmosphera.lib.options;

/** Lets the tests of the mods set options as a file does (the setters belong to this package). */
public final class OptionAccess {
    private OptionAccess() {
    }

    /** A value as it stands in a file; false when it is not allowed. */
    public static boolean set(AtmosOption<?> option, Object raw) {
        Object typed = option.fromFile(raw);
        if (typed == null) {
            return false;
        }
        option.setIfChanged(typed);
        return true;
    }

    public static void reset(AtmosOption<?> option) {
        set(option, option.defaultFileValue());
    }
}
