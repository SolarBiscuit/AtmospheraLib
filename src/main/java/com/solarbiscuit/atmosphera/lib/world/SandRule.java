package com.solarbiscuit.atmosphera.lib.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

/**
 * The family's one rule for where a rain spell blows sand or dust instead (0.17.10; Stratos's {@code Sandstorm} held it
 * before). Stratos's map, grains and server effects read it, and Gale's spindrift. Common code: no client classes.
 * <p>
 * In order:
 * <ol>
 *   <li>any precipitation there: nothing blows (a rainy or snowy beach is sandy by its Forge tag);</li>
 *   <li>{@code stratos:no_sandstorm}: nothing;</li>
 *   <li>{@code stratos:dust_storm} or a savanna: {@link Kind#DUST};</li>
 *   <li>badlands: {@link Kind#RED_SAND}; deserts and Forge's sandy biomes: {@link Kind#SAND};</li>
 *   <li>any other hot biome (base temperature above 1): {@link Kind#SAND}.</li>
 * </ol>
 * The two tags ship with Stratos. A server without it replaces the client's tags with its own and leaves these empty, so
 * their default entries are also matched by name.
 */
public final class SandRule {
    /** What blows. The ordinals are not saved or sent. */
    public enum Kind {
        NONE, SAND, RED_SAND, DUST;

        /** Sand or red sand: a full sandstorm, not a dust storm. */
        public boolean isSand() {
            return this == SAND || this == RED_SAND;
        }
    }

    /** The decision alone, from plain values. A class of its own, so that a unit test needs no registries. */
    static final class Decision {
        private Decision() {
        }

        static Kind of(boolean precipitation, boolean never, boolean dust, boolean badlands, boolean sandy,
                       float baseTemperature) {
            if (precipitation || never) {
                return Kind.NONE;
            }
            if (dust) {
                return Kind.DUST;
            }
            if (badlands) {
                return Kind.RED_SAND;
            }
            return sandy || baseTemperature > 1.0f ? Kind.SAND : Kind.NONE;
        }
    }

    private static final TagKey<Biome> NO_SANDSTORM = tag("stratos", "no_sandstorm");
    private static final TagKey<Biome> DUST_STORM = tag("stratos", "dust_storm");
    private static final TagKey<Biome> IS_DESERT = tag("forge", "is_desert");
    private static final TagKey<Biome> IS_SANDY = tag("forge", "is_sandy");
    /** The default entries of Stratos's tags, by name (see above). */
    private static final ResourceKey<Biome> SCRUBLAND = biome("biomesoplenty", "scrubland");
    private static final ResourceKey<Biome> WASTELAND = biome("biomesoplenty", "wasteland");
    private static final ResourceKey<Biome> WASTELAND_STEPPE = biome("biomesoplenty", "wasteland_steppe");

    private SandRule() {
    }

    /** What a rain spell blows at a position. Allocates nothing. Thread of the level. */
    public static Kind sandAt(Level level, BlockPos pos) {
        return kindOf(level.getBiome(pos), pos);
    }

    /** {@link #sandAt} for a biome the caller has read already. */
    public static Kind kindOf(Holder<Biome> biome, BlockPos pos) {
        return kindOf(biome, biome.value().getPrecipitationAt(pos));
    }

    /** {@link #sandAt} for a biome and the precipitation at the position, both read already. */
    public static Kind kindOf(Holder<Biome> biome, Biome.Precipitation precipitation) {
        if (precipitation != Biome.Precipitation.NONE) {
            return Kind.NONE;
        }
        return Decision.of(false, biome.is(NO_SANDSTORM) || biome.is(SCRUBLAND),
                biome.is(DUST_STORM) || biome.is(BiomeTags.IS_SAVANNA) || biome.is(WASTELAND) || biome.is(WASTELAND_STEPPE),
                biome.is(BiomeTags.IS_BADLANDS), biome.is(IS_DESERT) || biome.is(IS_SANDY),
                biome.value().getBaseTemperature());
    }

    private static TagKey<Biome> tag(String namespace, String path) {
        return TagKey.create(Registries.BIOME, new ResourceLocation(namespace, path));
    }

    private static ResourceKey<Biome> biome(String namespace, String path) {
        return ResourceKey.create(Registries.BIOME, new ResourceLocation(namespace, path));
    }
}
