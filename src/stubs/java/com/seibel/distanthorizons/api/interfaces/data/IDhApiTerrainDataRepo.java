package com.seibel.distanthorizons.api.interfaces.data;

import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public interface IDhApiTerrainDataRepo {
    DhApiResult<DhApiTerrainDataPoint[]> getColumnDataAtBlockPos(IDhApiLevelWrapper level, int blockX, int blockZ,
                                                                 IDhApiTerrainDataCache cache);

    IDhApiTerrainDataCache createSoftCache();
}
