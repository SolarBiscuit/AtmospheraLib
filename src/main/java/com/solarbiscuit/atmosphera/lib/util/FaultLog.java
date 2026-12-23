package com.solarbiscuit.atmosphera.lib.util;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 0.19.2 (CN-LIB-2): a fault the library goes on from is logged once per source, with its stack trace. Such faults were
 * swallowed: a broken hook or provider lost its effect and nothing said why. Any thread; a repeat allocates nothing.
 */
public final class FaultLog {
    /** Sources remembered; past it nothing more is logged (a source name built from changing values must not fill it). */
    static final int MAX_SOURCES = 256;
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

    private FaultLog() {
    }

    /** Logs {@code e} the first time {@code source} fails; true when it did. {@code effect}: what the player loses. */
    public static boolean once(String source, String effect, Throwable e) {
        if (SEEN.contains(source) || SEEN.size() >= MAX_SOURCES || !SEEN.add(source)) {
            return false;
        }
        AtmospheraLib.LOGGER.warn("[Atmosphera] {} failed: {} (logged once)", source, effect, e);
        return true;
    }

    /** For tests. */
    static void clear() {
        SEEN.clear();
    }
}
