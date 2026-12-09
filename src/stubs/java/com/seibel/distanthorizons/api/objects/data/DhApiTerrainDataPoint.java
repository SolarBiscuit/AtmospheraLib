package com.seibel.distanthorizons.api.objects.data;

import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public class DhApiTerrainDataPoint {
    public byte detailLevel;
    public int blockLightLevel;
    public int skyLightLevel;
    public int bottomYBlockPos;
    public int topYBlockPos;
    public IDhApiBlockStateWrapper blockStateWrapper;
}
