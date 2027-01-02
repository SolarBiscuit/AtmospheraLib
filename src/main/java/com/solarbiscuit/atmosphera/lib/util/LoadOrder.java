package com.solarbiscuit.atmosphera.lib.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * 0.24.7 (LB-24): Forge builds the mods on several threads, so what they register here arrives in another order at every launch.
 * Graphics drivers keep finished programs on disk under the text of their source. Whatever ends up in that text is put in a
 * fixed order first, or the driver compiles every program of the family, and every patched one of the game, again each time.
 */
public final class LoadOrder {
    private LoadOrder() {
    }

    /**
     * The same entries in an order that does not depend on which mod was faster: the first {@code own} stay where they are, the
     * others follow by key. Entries with the same key keep their order, so one mod's entries under its id stay as it wrote them.
     */
    public static <T> List<T> fixed(List<T> registered, int own, Function<? super T, String> key) {
        List<T> out = new ArrayList<>(registered);
        out.subList(own, out.size()).sort(Comparator.comparing(key));
        return List.copyOf(out);
    }
}
