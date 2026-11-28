package com.gonk.atlas.world;

import java.util.List;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;

// A region preset's structure rules (#10), checked where a structure would start (the chunk its
// start piece is in). Structures already follow their biomes, so a preset's biome whitelist does
// most of the theming by itself; these rules are for the rest:
//
//   structuresBlock   never start here
//   structuresOnly    when set, nothing else starts here
//   structureExempt   (top level) always allowed, whatever a preset says - strongholds by default,
//                     so the End stays reachable
//
// A structure starting just outside the region can still reach into it. Only the overworld.
public final class PresetStructures {
    private PresetStructures() {
    }

    public static boolean blocked(ChunkGenerator generator, Holder<Structure> structure, ChunkPos pos) {
        if (!PresetBiomes.isOverworld(generator)) {
            return false;
        }
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return false;
        }
        final AtlasGeometry.Sample s = RegionLookup.chunk(g, pos.x, pos.z);
        if (s.plate() == null) {
            return false;
        }
        final RegionPresets.Preset p = rolls.presets().at(s.plate(), s.region());
        if (p == null || (p.structuresBlock().isEmpty() && p.structuresOnly().isEmpty())) {
            return false;
        }
        if (matches(structure, rolls.presets().structureExempt())) {
            return false;
        }
        final boolean block = matches(structure, p.structuresBlock())
                || (!p.structuresOnly().isEmpty() && !matches(structure, p.structuresOnly()));
        if (block) {
            RegionStats.count("structure " + structure.unwrapKey().map(k -> k.location().toString()).orElse("?")
                    + " blocked by preset " + p.id());
        }
        return block;
    }

    private static boolean matches(Holder<Structure> structure, List<String> entries) {
        for (String e : entries) {
            if (e.startsWith("#")) {
                final ResourceLocation id = ResourceLocation.tryParse(e.substring(1));
                if (id != null && structure.is(TagKey.create(Registries.STRUCTURE, id))) {
                    return true;
                }
            } else {
                final ResourceLocation id = ResourceLocation.tryParse(e);
                if (id != null && structure.is(id)) {
                    return true;
                }
            }
        }
        return false;
    }
}
