package me.cortex.voxy.client.api.ext;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Compile-only stand-in for NeoVoxy's interface of the same name (checked against NeoVoxy 1.49.0, API 7): only the
 * members AtmospheraLib implements. Never shipped; at run time NeoVoxy's own interface is loaded.
 */
public interface LodShaderExtension {
    String id();

    default int materialBitsFor(BlockState state) {
        return 0;
    }

    default String glslCommon() {
        return "";
    }

    default String glslVertex() {
        return "";
    }

    default String glslFragment() {
        return "";
    }

    default int requires() {
        return 0;
    }

    default void beforeLodDraw(boolean translucent) {
    }

    default boolean animating() {
        return false;
    }

    // API 3

    default int emitterWordFor(BlockState state) {
        return 0;
    }

    default void sectionEmitters(int lodLevel, int sectionX, int sectionY, int sectionZ, long[] emitters, int count) {
    }

    // API 4

    default void sectionColumns(int lodLevel, int sectionX, int sectionY, int sectionZ, short[] top, short[] water) {
    }

    default String glslFog() {
        return "";
    }

    default void fogData(float[] out) {
    }

    // API 5

    default int targetApi() {
        return 4;
    }

    default int animationRefreshHz() {
        return 0;
    }

    default void afterLodDraw(boolean translucent) {
    }

    default void beforeComposite() {
    }

    default void afterComposite() {
    }

    // API 7

    default void onWorldClosed() {
    }
}
