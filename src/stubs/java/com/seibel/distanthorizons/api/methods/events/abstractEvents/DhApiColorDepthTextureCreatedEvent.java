package com.seibel.distanthorizons.api.methods.events.abstractEvents;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;

/** Compile-only stand-in for Distant Horizons' API class (see DhApiBeforeRenderEvent; checked against DH 3.2.0). */
public abstract class DhApiColorDepthTextureCreatedEvent {
    public abstract void onResize(DhApiEventParam<EventParam> event);

    public static class EventParam {
        public final int previousWidth;
        public final int previousHeight;
        public final int newWidth;
        public final int newHeight;

        public EventParam(int previousWidth, int previousHeight, int newWidth, int newHeight) {
            this.previousWidth = previousWidth;
            this.previousHeight = previousHeight;
            this.newWidth = newWidth;
            this.newHeight = newHeight;
        }
    }
}
