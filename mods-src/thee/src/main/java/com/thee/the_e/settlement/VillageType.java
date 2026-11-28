package com.thee.the_e.settlement;

import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

// Which kind of place a settlement sits in — "plains", "desert", "jungle" and so on.
//
// LIFTED OUT OF `production/ProductionService` when that package was deleted, because the
// village type outlived the thing that computed it: `ProjectService` biases a settlement's
// project bills by it (`ProjectProfiles.weightFor`), so a desert town asks for different
// materials from a taiga one. That is a flavour system worth keeping and it is the only
// surviving reader.
//
// Resolved from the game's OWN structure placement tags rather than from a hand-written biome
// list. The tag says which village the world generator would actually put here, which is a
// better answer than any table we could maintain, and it picks up modded village types for
// free — Katter's Structures adds five, and a tag for a mod that is not loaded is simply
// absent and never matches rather than erroring.
//
// WHAT WAS DROPPED WITH `production/`: a datapack `biome_categories` id-list that acted as a
// fallback for biomes no tag recognises. It went with its datapack file. The degradation is
// graceful and was already handled upstream — an unrecognised biome answers "" and
// `ProjectProfiles.weightFor` treats an empty type as "no bias", which is exactly right for
// a place whose character we cannot name.
public final class VillageType {

    private static final Map<String, TagKey<Biome>> VILLAGE_TAGS = buildVillageTags();

    private VillageType() {
    }

    private static Map<String, TagKey<Biome>> buildVillageTags() {
        Map<String, TagKey<Biome>> tags = new LinkedHashMap<>();
        tags.put("plains", biomeTag("minecraft", "has_structure/village_plains"));
        tags.put("desert", biomeTag("minecraft", "has_structure/village_desert"));
        tags.put("savanna", biomeTag("minecraft", "has_structure/village_savanna"));
        tags.put("taiga", biomeTag("minecraft", "has_structure/village_taiga"));
        tags.put("snowy", biomeTag("minecraft", "has_structure/village_snowy"));
        // Katter's Structures — real additional village types, not a flavour guess.
        tags.put("jungle", biomeTag("kattersstructures", "has_structure/jungle_village"));
        tags.put("swamp", biomeTag("kattersstructures", "has_structure/swamp_village"));
        tags.put("badlands", biomeTag("kattersstructures", "has_structure/mesa_village"));
        tags.put("ocean", biomeTag("kattersstructures", "has_structure/ocean_village"));
        tags.put("mountain", biomeTag("kattersstructures", "has_structure/sky_village"));
        return Map.copyOf(tags);
    }

    private static TagKey<Biome> biomeTag(String namespace, String path) {
        return TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    // The village type for this position, or "" when nothing recognises the biome.
    //
    // Called once, at charter, and never recomputed — the type is identity, like the name,
    // and a settlement should not change character because world generation around it did.
    public static String resolve(ServerLevel level, BlockPos pos) {
        Holder<Biome> biome = level.getBiome(pos);
        for (Map.Entry<String, TagKey<Biome>> entry : VILLAGE_TAGS.entrySet()) {
            if (biome.is(entry.getValue())) {
                return entry.getKey();
            }
        }
        return "";
    }

    // Only for logs and command output: the biome id, when the type comes back empty and
    // somebody needs to know what it actually looked at.
    public static String biomeIdAt(ServerLevel level, BlockPos pos) {
        ResourceKey<Biome> key = level.getBiome(pos).unwrapKey().orElse(null);
        return key == null ? "<unregistered biome>" : key.location().toString();
    }
}
