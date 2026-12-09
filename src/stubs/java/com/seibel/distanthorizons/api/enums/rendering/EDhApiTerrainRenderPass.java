package com.seibel.distanthorizons.api.enums.rendering;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public enum EDhApiTerrainRenderPass {
    OPAQUE,
    OPAQUE_WITHOUT_SSAO,
    TRANSPARENT
}
