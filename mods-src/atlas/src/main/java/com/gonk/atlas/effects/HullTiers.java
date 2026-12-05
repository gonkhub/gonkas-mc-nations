package com.gonk.atlas.effects;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;

// Submarine hull crush depth by MATERIAL FAMILY (#59), read by the Create Deep Seas hook
// (compat.HullStrengthMixin). Deep Seas rates every block on its own from hardness and blast
// resistance, so an industrial iron window cracked at 1 block and an iron block held to 161.
// Here every iron-like block rates as iron, every stone-like block as stone, and so on:
//
//   wood     24   shallows only
//   stone    45   all of the ocean as it was before depth (#59)
//   iron    100   the deeps; copper, brass and steel count as iron, so Create's diving gear and
//                 pressurized glass do too
//   abyssal 300   anything: obsidian, netherite, reinforced deepslate, and atlas's own Deep Chitin
//                 blocks (hull plate, reinforced glass, abyssal lamp)
//                 and the Deep Chitin casing set (encased shafts, gearboxes, ...)
//
// Trenches are 100-115 deep, so only the abyssal family goes all the way down. A block in no
// family keeps Deep Seas' own rating (machinery, Deep Seas' own parts, plain glass).
public final class HullTiers {
    public enum Tier {
        WOOD(24, 0.85f), STONE(45, 0.6f), IRON(100, 0.1f), ABYSSAL(300, 0.01f);

        public final int depth;
        public final float chance;

        Tier(int depth, float chance) {
            this.depth = depth;
            this.chance = chance;
        }
    }

    private static final Map<Block, Object> CACHE = new ConcurrentHashMap<>();
    private static final Object NONE = new Object();

    private HullTiers() {
    }

    // The block's family, or null when Deep Seas' own rating should stand.
    public static Tier of(BlockState state) {
        final Object hit = CACHE.computeIfAbsent(state.getBlock(), b -> {
            final Tier t = classify(BuiltInRegistries.BLOCK.getKey(b), state.getSoundType());
            return t == null ? NONE : t;
        });
        return hit == NONE ? null : (Tier) hit;
    }

    static Tier classify(ResourceLocation id, SoundType sound) {
        final String ns = id.getNamespace();
        final String p = id.getPath();
        // Drivetrain encased in hull plate (#78): Create Encased's deep_chitin_* set, registered in
        // kubejs/startup_scripts/deep_chitin_casing.js, rates as the plate it is cased in.
        if (p.startsWith("deep_chitin_")) {
            return Tier.ABYSSAL;
        }
        if ("atlas".equals(ns) && !p.equals("trawl_net")) {
            return Tier.ABYSSAL;
        }
        if (p.contains("obsidian") || p.contains("netherite") || p.equals("reinforced_deepslate")) {
            return Tier.ABYSSAL;
        }
        if (p.contains("pressurizer")) {
            return Tier.IRON;
        }
        if ("create_submarine".equals(ns)) {
            return null;
        }
        if (p.contains("glass") || p.contains("window") && !p.contains("iron")) {
            return null;
        }
        if (p.contains("iron") || p.contains("copper") || p.contains("brass") || p.contains("steel")
                || sound == SoundType.METAL || sound == SoundType.COPPER || sound == SoundType.COPPER_BULB
                || sound == SoundType.COPPER_GRATE || sound == SoundType.NETHERITE_BLOCK) {
            return Tier.IRON;
        }
        if (sound == SoundType.WOOD || sound == SoundType.BAMBOO_WOOD || sound == SoundType.CHERRY_WOOD
                || sound == SoundType.NETHER_WOOD || sound == SoundType.BAMBOO
                || p.contains("planks") || p.endsWith("_log") || p.endsWith("_wood") || p.contains("wooden")) {
            return Tier.WOOD;
        }
        if (sound == SoundType.STONE || sound == SoundType.DEEPSLATE || sound == SoundType.DEEPSLATE_BRICKS
                || sound == SoundType.DEEPSLATE_TILES || sound == SoundType.POLISHED_DEEPSLATE
                || sound == SoundType.TUFF || sound == SoundType.TUFF_BRICKS || sound == SoundType.POLISHED_TUFF
                || sound == SoundType.BASALT || sound == SoundType.CALCITE || sound == SoundType.DRIPSTONE_BLOCK
                || sound == SoundType.NETHER_BRICKS || sound == SoundType.MUD_BRICKS || sound == SoundType.PACKED_MUD
                || p.contains("stone") || p.contains("brick") || p.contains("cobble") || p.contains("concrete")
                || p.contains("terracotta") || p.contains("prismarine")) {
            return Tier.STONE;
        }
        return null;
    }
}
