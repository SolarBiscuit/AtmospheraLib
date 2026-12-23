package com.solarbiscuit.atmosphera.lib.mesh;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;

import java.util.ArrayList;
import java.util.List;

/**
 * Registered mesh hooks, each tied to a feature. The {@link com.solarbiscuit.atmosphera.lib.state.AtmosState}
 * snapshot resolves them into plain arrays of the hooks whose features are active, which the Xenon mixins read.
 */
public final class MeshHooks {
    public record BlockEntry(AtmosFeature feature, BlockMeshHook hook) {
    }

    public record FluidEntry(AtmosFeature feature, FluidMeshHook hook) {
    }

    private static final List<BlockEntry> BLOCK = new ArrayList<>();
    private static final List<FluidEntry> FLUID = new ArrayList<>();

    private MeshHooks() {
    }

    /** The feature must declare {@link AtmosFeature.Uses#MESH_BITS} (and LIGHT_BITS if it writes light bits). */
    public static synchronized void registerBlock(AtmosFeature feature, BlockMeshHook hook) {
        java.util.Objects.requireNonNull(hook, "hook");
        requireMesh(feature);
        BLOCK.add(new BlockEntry(feature, hook));
        blockView = List.copyOf(BLOCK);
    }

    public static synchronized void registerFluid(AtmosFeature feature, FluidMeshHook hook) {
        java.util.Objects.requireNonNull(hook, "hook");
        requireMesh(feature);
        FLUID.add(new FluidEntry(feature, hook));
        fluidView = List.copyOf(FLUID);
    }

    /**
     * 0.11.1: immutable views, replaced on each registration, so readers (Voxy's bake threads, per block state) take no
     * lock and copy nothing.
     */
    private static volatile List<BlockEntry> blockView = List.of();
    private static volatile List<FluidEntry> fluidView = List.of();

    public static List<BlockEntry> blockHooks() {
        return blockView;
    }

    public static List<FluidEntry> fluidHooks() {
        return fluidView;
    }

    /**
     * The block state at {@code (x, y, z)} for a mesh hook, from the {@code level} the hook was given: Xenon's
     * int-coordinate {@code WorldSlice.getBlockState(x, y, z)} when it is a slice (no BlockPos, no ThreadLocal),
     * the generic path otherwise. Allocation-free.
     * <p>
     * A slice holds the meshed section plus a 2-block margin: hooks may read at most 2 blocks outside the block's own
     * section (in practice: the 6 direct neighbours, or a short column walk within the margin). Reads further out are
     * not guaranteed to see the world.
     */
    public static net.minecraft.world.level.block.state.BlockState blockAt(net.minecraft.world.level.BlockGetter level,
                                                                       int x, int y, int z) {
        return XenonReads.blockAt(level, x, y, z);
    }

    private static void requireMesh(AtmosFeature feature) {
        if (!feature.uses(AtmosFeature.Uses.MESH_BITS) && !feature.uses(AtmosFeature.Uses.LIGHT_BITS)) {
            throw new IllegalArgumentException(feature.id() + " registers a mesh hook but does not declare Uses.MESH_BITS");
        }
    }
}
