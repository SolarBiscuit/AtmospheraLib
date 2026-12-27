package com.solarbiscuit.atmosphera.lib.compat.lod;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * 0.13.8: hides the LOD host's own clouds while a family mod draws clouds of its own. Distant Horizons draws a cloud
 * layer (box group {@code DistantHorizons:Clouds}) that covers Atmosphera's clouds; NeoVoxy draws none, so only the DH
 * bridge asks {@link #hideNow()} today ({@code DhEventListeners.clouds()} cancels the group's draw). Removed in 0.17.0 with
 * Atmosphera's old clouds, back in 0.23.2 for the new ones.
 * <p>
 * The host's own cloud setting is never changed: its clouds come back on the first frame no owner asks to hide them
 * (the mod's clouds switched off, the override option off, or the mod gone).
 */
public final class LodHostClouds {
    private record Owner(String id, BooleanSupplier hide) {
    }

    private static final List<Owner> OWNERS = new CopyOnWriteArrayList<>();
    private static volatile String hiddenBy;
    private static volatile long cancels;
    /** Render thread only. */
    private static long decidedFrame = Long.MIN_VALUE;
    private static boolean decided;

    private LodHostClouds() {
    }

    /**
     * Registers a mod that may hide the LOD host's clouds. {@code hide} is asked on the render thread, once per host
     * cloud draw: keep it cheap. Re-registering an id replaces the earlier supplier.
     */
    public static void register(String owner, BooleanSupplier hide) {
        OWNERS.removeIf(o -> o.id.equals(owner));
        OWNERS.add(new Owner(owner, hide));
    }

    /**
     * True while any owner asks to hide the host's clouds this frame. Decided once per frame (0.13.9: DH asks once per
     * cloud box group, about 80 times a frame). A throwing owner is logged once and dropped.
     */
    public static boolean hideNow() {
        long frame = AtmosClient.frame();
        if (frame == decidedFrame) {
            return decided;
        }
        decidedFrame = frame;
        decided = decide();
        return decided;
    }

    private static boolean decide() {
        for (Owner o : OWNERS) {
            boolean hide;
            try {
                hide = o.hide.getAsBoolean();
            } catch (RuntimeException e) {
                OWNERS.remove(o);
                AtmospheraLib.LOGGER.warn("[Atmosphera] LOD host cloud owner {} threw; it no longer hides the host's "
                        + "clouds", o.id, e);
                continue;
            }
            if (hide) {
                hiddenBy = o.id;
                return true;
            }
        }
        hiddenBy = null;
        return false;
    }

    /** Called by a host bridge each time it canceled one of its cloud draws. */
    public static void canceled() {
        cancels++;
    }

    /** One status fragment, such as {@code "hidden by atmosphera (1234 cancels)"}, or {@code "shown"}. */
    public static String describe() {
        if (OWNERS.isEmpty()) {
            return "shown (no owner)";
        }
        String by = hiddenBy;
        return by != null ? "hidden by " + by + " (" + cancels + " cancels)" : "shown (" + cancels + " cancels so far)";
    }
}
