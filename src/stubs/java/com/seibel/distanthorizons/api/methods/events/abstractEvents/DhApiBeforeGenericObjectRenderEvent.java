package com.seibel.distanthorizons.api.methods.events.abstractEvents;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;

/** Compile-only stand-in for Distant Horizons' API class (see DhApiBeforeRenderEvent; checked against DH 3.4.0). */
public abstract class DhApiBeforeGenericObjectRenderEvent {
    public abstract void beforeRender(DhApiCancelableEventParam<EventParam> event);

    public static class EventParam extends DhApiRenderParam {
        public long boxGroupId;
        public String resourceLocationNamespace;
        public String resourceLocationPath;
    }
}
