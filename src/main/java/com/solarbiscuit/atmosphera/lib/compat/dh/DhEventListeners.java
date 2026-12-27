package com.solarbiscuit.atmosphera.lib.compat.dh;

import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeApplyShaderRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeFogRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeGenericObjectRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiColorDepthTextureCreatedEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelUnloadEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodFogChain;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodHostClouds;

/**
 * 0.12.0: the Distant Horizons event listeners besides {@link DhRenderListener}. Each factory is called by
 * {@link DhBridge#init()} only when DH is installed (the classes extend DH API classes; {@code src/stubs} at compile
 * time). DH fires them on the render thread. No allocation per event.
 */
final class DhEventListeners {
    private DhEventListeners() {
    }

    /** DH (re)created its color and depth textures: re-read the ids. */
    static Object textures() {
        return new DhApiColorDepthTextureCreatedEvent() {
            @Override
            public void onResize(DhApiEventParam<EventParam> event) {
                DhBridge.invalidate();
            }
        };
    }

    static Object levelUnload() {
        return new DhApiLevelUnloadEvent() {
            @Override
            public void onLevelUnload(DhApiEventParam<EventParam> event) {
                DhBridge.levelUnloaded();
            }
        };
    }

    /** DH's fog pass: canceled while a LOD fog provider owns the LOD fog (Atmosphera's haze does it once, later). */
    static Object fog() {
        return new DhApiBeforeFogRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<EventParam> event) {
                if (LodFogChain.ownedNow()) {
                    event.cancelEvent();
                    DhBridge.fogCancels++;
                }
            }
        };
    }

    /**
     * 0.13.8 to 0.16.1, back in 0.23.2: DH's own clouds (generic box group {@code DistantHorizons:Clouds}, one or more layers) are not
     * drawn while a family mod draws clouds of its own ({@link LodHostClouds}). DH's cloud setting is left alone.
     */
    static Object clouds() {
        return new DhApiBeforeGenericObjectRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<EventParam> event) {
                EventParam p = event.value;
                if (p != null && "DistantHorizons".equals(p.resourceLocationNamespace)
                        && p.resourceLocationPath != null && p.resourceLocationPath.startsWith("Clouds")
                        && LodHostClouds.hideNow()) {
                    event.cancelEvent();
                    LodHostClouds.canceled();
                }
            }
        };
    }

    /** Before DH composites its LODs: the LOD surface pass over DH's color. */
    static Object surface() {
        return new DhApiBeforeApplyShaderRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
                DhSurfacePass.run();
            }
        };
    }
}
