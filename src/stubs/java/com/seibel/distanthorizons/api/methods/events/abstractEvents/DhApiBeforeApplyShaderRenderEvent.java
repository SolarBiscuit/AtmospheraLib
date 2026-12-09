package com.seibel.distanthorizons.api.methods.events.abstractEvents;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;

/** Compile-only stand-in for Distant Horizons' API class (see DhApiBeforeRenderEvent; checked against DH 3.2.0). */
public abstract class DhApiBeforeApplyShaderRenderEvent {
    public abstract void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event);
}
