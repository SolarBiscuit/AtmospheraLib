package com.seibel.distanthorizons.api.interfaces.block;

import com.seibel.distanthorizons.api.interfaces.IDhApiUnsafeWrapper;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public interface IDhApiBlockStateWrapper extends IDhApiUnsafeWrapper {
    boolean isAir();

    boolean isLiquid();

    byte getMaterialId();
}
