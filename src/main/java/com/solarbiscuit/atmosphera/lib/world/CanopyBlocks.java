package com.solarbiscuit.atmosphera.lib.world;

import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * (lib 0.17.8) How a block state takes part in a tree canopy, for the column field's rain top under canopies
 * ({@link ColumnField#canopyDepth}): rain that falls on leaves still drips to the ground below, so a puddle or a wet
 * surface may form there, while a roof keeps it dry.
 * <ul>
 *   <li>{@link #CAP}: leaves ({@code LeavesBlock} or {@code #minecraft:leaves}) and huge mushroom caps (red and brown
 *       mushroom blocks). A canopy starts at one of these.</li>
 *   <li>{@link #BODY}: logs, wood and stems ({@code #minecraft:logs}) and the mushroom stem, the trunks and branches
 *       inside a canopy. They count only below a cap, so a log roof with nothing on it still keeps rain out.</li>
 *   <li>{@link #OPEN}: blocks rain passes (air, plants, vines): the heightmap's rule, no motion block and no fluid.</li>
 *   <li>{@link #FENCE} (0.17.11): fences, fence gates, iron bars and chains: rain stops at them as at a {@link #STOP}, but
 *       wind and what it carries blow through their gaps ({@link #windDepth}). Glass panes and walls are not among them.</li>
 *   <li>{@link #STOP}: everything else: where rain stops below the canopy (ground, a roof, water).</li>
 * </ul>
 * Cached by block-state id like {@link CasterTable}; reset at login and when the server's tags arrive. Render thread
 * only.
 */
public final class CanopyBlocks {
    public static final int STOP = 1;
    public static final int OPEN = 2;
    public static final int CAP = 3;
    public static final int BODY = 4;
    public static final int FENCE = 5;
    private static final int UNKNOWN = 0;

    private static byte[] table = new byte[0];

    private CanopyBlocks() {
    }

    public static void reset() {
        table = new byte[0];
    }

    /** {@link #STOP}, {@link #OPEN}, {@link #CAP}, {@link #BODY} or {@link #FENCE}. */
    public static int of(BlockState state) {
        int id = Block.getId(state);
        if (id < 0 || (id == 0 && !state.isAir())) {
            return classify(state);
        }
        if (id >= table.length) {
            int size = Math.max(Block.BLOCK_STATE_REGISTRY.size(), id + 1);
            byte[] grown = new byte[size];
            System.arraycopy(table, 0, grown, 0, table.length);
            table = grown;
        }
        int cached = table[id];
        if (cached == UNKNOWN) {
            cached = classify(state);
            table[id] = (byte) cached;
        }
        return cached;
    }

    private static int classify(BlockState state) {
        try {
            if (state.isAir()) {
                return OPEN;
            }
            Block block = state.getBlock();
            if (block == Blocks.MUSHROOM_STEM || state.is(BlockTags.LOGS)) {
                return BODY;
            }
            if (block instanceof LeavesBlock || block instanceof HugeMushroomBlock || state.is(BlockTags.LEAVES)) {
                return CAP;
            }
            if (state.getFluidState().isEmpty() && fence(state, block)) {
                return FENCE;
            }
            // Heightmap.Types.MOTION_BLOCKING's rule: what the rain top already stops at.
            return state.blocksMotion() || !state.getFluidState().isEmpty() ? STOP : OPEN;
        } catch (RuntimeException e) {
            return STOP;
        }
    }

    private static boolean fence(BlockState state, Block block) {
        // Glass panes are iron bars by class, and closed by nature.
        return state.is(BlockTags.FENCES) || state.is(BlockTags.FENCE_GATES)
                || block instanceof net.minecraft.world.level.block.FenceBlock
                || block instanceof net.minecraft.world.level.block.FenceGateBlock
                || block instanceof net.minecraft.world.level.block.ChainBlock
                || block == Blocks.IRON_BARS;
    }

    /**
     * Blocks from {@code topY} down to where wind is stopped too (0.17.11), 0 unless the block there is a {@link #FENCE}.
     * Fences and open blocks (air under a hanging fence) are passed until anything else. {@code topY} is where rain stops
     * under a canopy. 0 as well when nothing is found within {@code maxDepth}. Pure, for tests.
     */
    public static int windDepth(int topY, int bottomY, int maxDepth, java.util.function.IntUnaryOperator kindAt) {
        if (topY < bottomY || kindAt.applyAsInt(topY) != FENCE) {
            return 0;
        }
        for (int y = topY - 1; y >= bottomY && topY - y <= maxDepth; y--) {
            int kind = kindAt.applyAsInt(y);
            if (kind != FENCE && kind != OPEN) {
                return topY - y;
            }
        }
        return 0;
    }

    /**
     * Blocks from the rain top down to where rain stops under a canopy, 0 when there is none. {@code topY} is the
     * block the rain top stands on (MOTION_BLOCKING minus 1); {@code kindAt} gives the kind at a y. The canopy must
     * start with a {@link #CAP} at {@code topY}; caps, bodies and open blocks below it are passed until a {@link #STOP}
     * block, whose top becomes the rain top under the canopy. If no stop is found down to {@code bottomY} (or the
     * depth would pass {@code maxDepth}), the answer is 0: the column keeps its rain top. Pure, for tests.
     */
    public static int canopyDepth(int topY, int bottomY, int maxDepth, java.util.function.IntUnaryOperator kindAt) {
        if (topY < bottomY || kindAt.applyAsInt(topY) != CAP) {
            return 0;
        }
        for (int y = topY - 1; y >= bottomY && topY - y <= maxDepth; y--) {
            int kind = kindAt.applyAsInt(y);
            if (kind == STOP || kind == FENCE) {
                return topY - y;
            }
        }
        return 0;
    }
}
