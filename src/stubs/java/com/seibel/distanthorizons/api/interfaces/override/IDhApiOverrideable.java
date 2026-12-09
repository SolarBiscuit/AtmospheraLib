package com.seibel.distanthorizons.api.interfaces.override;

import com.seibel.distanthorizons.coreapi.interfaces.dependencyInjection.IBindable;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public interface IDhApiOverrideable extends IBindable {
    /** DH's default is 10; DH's own objects use -1, and the highest bound priority wins. */
    default int getPriority() {
        return 10;
    }
}
