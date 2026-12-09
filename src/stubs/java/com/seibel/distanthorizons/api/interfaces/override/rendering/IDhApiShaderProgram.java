package com.seibel.distanthorizons.api.interfaces.override.rendering;

import com.seibel.distanthorizons.api.interfaces.override.IDhApiOverrideable;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3f;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public interface IDhApiShaderProgram extends IDhApiOverrideable {
    boolean overrideThisFrame();

    int getId();

    void free();

    void bind();

    void unbind();

    void fillUniformData(DhApiRenderParam renderParameters);

    void setModelOffsetPos(DhApiVec3f modelOffsetPos);

    void bindVertexBuffer(int vbo);
}
