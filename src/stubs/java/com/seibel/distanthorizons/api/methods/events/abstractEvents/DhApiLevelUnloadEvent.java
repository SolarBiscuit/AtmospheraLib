package com.seibel.distanthorizons.api.methods.events.abstractEvents;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;

/** Compile-only stand-in for Distant Horizons' API class (see DhApiBeforeRenderEvent; checked against DH 3.2.0). */
public abstract class DhApiLevelUnloadEvent {
    public abstract void onLevelUnload(DhApiEventParam<EventParam> event);

    public static class EventParam {
    }
}
