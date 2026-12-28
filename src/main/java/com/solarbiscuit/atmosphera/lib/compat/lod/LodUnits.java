package com.solarbiscuit.atmosphera.lib.compat.lod;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 0.12.0 (NV-4): texture units for samplers on LOD terrain, handed out by name. NeoVoxy binds 0-7 during its LOD draws
 * and composite; units 8-15 are the extensions' (NeoVoxy API 5 documents 8-15; API 4 documented 8-13, and 14 and 15
 * were already free). Before this, each mod picked a constant (lib 10 and 11, Lumis 13, 14 and 15), so a new user could
 * overlap one without any error.
 * <p>
 * {@link #claim} with a preferred unit returns that unit when it is free (so the existing units keep their numbers and
 * the GLSL {@code binding = N} stays the same), otherwise the next free one, and logs the clash. Claim during client
 * setup, before the LOD shaders are built. Any thread.
 */
public final class LodUnits {
    public static final int FIRST = 8;
    public static final int LAST = 15;

    /** The cloud shadow map (again since 0.23.6). */
    public static final int CLOUD_SHADOW = 10;
    /** The lib's own: the sky view (unchanged since 0.6). */
    public static final int SKY_VIEW = 11;
    /** 0.12.1: the shared LOD terrain field ({@code world.LodTerrain.GLSL_DECL}), bound by the lib. */
    public static final int LOD_TERRAIN = 12;

    private static final Map<Integer, String> OWNERS = new LinkedHashMap<>();

    static {
        OWNERS.put(CLOUD_SHADOW, "atmospheralib:cloud_shadow");
        OWNERS.put(SKY_VIEW, "atmospheralib:sky_view");
        OWNERS.put(LOD_TERRAIN, "atmospheralib:lod_terrain");
    }

    private LodUnits() {
    }

    /**
     * A unit for {@code name}: {@code preferred} when free (or already this name's), otherwise the lowest free unit in
     * 8-15; -1 when all are taken (the caller should leave its LOD sampler off).
     */
    public static synchronized int claim(String name, int preferred) {
        java.util.Objects.requireNonNull(name, "name");
        for (Map.Entry<Integer, String> e : OWNERS.entrySet()) {
            if (e.getValue().equals(name)) {
                return e.getKey(); // 0.18.0 (COMPAT-029): asked again, the same unit
            }
        }
        String owner = OWNERS.get(preferred);
        if (preferred >= FIRST && preferred <= LAST && owner == null) {
            OWNERS.put(preferred, name);
            return preferred;
        }
        for (int unit = FIRST; unit <= LAST; unit++) {
            if (!OWNERS.containsKey(unit)) {
                OWNERS.put(unit, name);
                AtmospheraLib.LOGGER.warn("LOD texture unit {} for {} is {}; using unit {} instead.", preferred, name,
                        owner == null ? "outside 8-15" : "taken by " + owner, unit);
                return unit;
            }
        }
        AtmospheraLib.LOGGER.error("No LOD texture unit left for {} (8-15 taken: {}).", name, OWNERS);
        return -1;
    }

    /** Who holds each unit, for {@code /atmosphera status}. */
    public static synchronized String describe() {
        StringBuilder out = new StringBuilder("LOD units:");
        for (Map.Entry<Integer, String> e : OWNERS.entrySet()) {
            out.append(' ').append(e.getKey()).append('=').append(e.getValue());
        }
        return out.toString();
    }
}
