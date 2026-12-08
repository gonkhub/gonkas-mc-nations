package com.gonk.atlas.world;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.datafixers.util.Pair;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.mixin.MultiNoiseBiomeSourceAccessor;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.LevelStem;
import net.neoforged.fml.ModList;

// A region preset's biome whitelist (#10). Called by MultiNoiseBiomeSourceMixin for every biome
// lookup in the overworld. Outside a preset region with a whitelist it answers null at once and
// the lookup goes on as before. Inside one it works the biome out as the source would
// (TerraBlender's positional lookup when TerraBlender is installed, vanilla's otherwise); a biome
// not on the whitelist is swapped for the allowed biome NEAREST IN CLIMATE: the same search
// vanilla does, over a parameter list holding only the allowed biomes' own climate points. So a
// "badlands only" preset puts eroded badlands where the mountains are and wooded badlands where
// it is wet, instead of one biome stamped everywhere.
//
// Kept as generated:
//   cave biomes        lush caves, dripstone, deep dark, BOP's grottos: biomes none of whose
//                      climate points reach the surface (depth 0). A surface biome carried on
//                      underground - vanilla places every surface biome at depth 0 and 1 - is
//                      swapped like any other, or a region's hills would keep their old biome
//   water              oceans and rivers, when the preset keeps water (the default)
//   off the land       at sea (d > 1.05), as everywhere else in atlas
//
// Only biomes the overworld can generate count: the chunk generator decorates from a feature
// index built over the biome source's possible biomes, and a biome outside it would break
// decoration. A whitelisted biome from another dimension is dropped with a warning.
//
// Built lazily on first use, because TerraBlender fills in its tables after server start.
public final class PresetBiomes {
    private record Built(Set<ResourceKey<Biome>> allowed, Climate.ParameterList<Holder<Biome>> list) {
    }

    private static final Built NONE = new Built(Set.of(), null);
    private static volatile BiomeSource overworldSource;
    private static volatile ChunkGenerator overworldGenerator;
    private static volatile Registry<Biome> biomes;
    private static final Map<RegionPresets.Preset, Built> built = new ConcurrentHashMap<>();
    private static volatile List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points;
    private static volatile Set<ResourceKey<Biome>> caves = Set.of();

    private PresetBiomes() {
    }

    static void start(MinecraftServer server) {
        built.clear();
        points = null;
        caves = Set.of();
        if (server == null) {
            overworldSource = null;
            overworldGenerator = null;
            biomes = null;
            return;
        }
        final LevelStem stem = server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).get(LevelStem.OVERWORLD);
        overworldGenerator = stem == null ? null : stem.generator();
        overworldSource = overworldGenerator == null ? null : overworldGenerator.getBiomeSource();
        biomes = server.registryAccess().registryOrThrow(Registries.BIOME);
    }

    public static boolean isOverworld(ChunkGenerator generator) {
        return generator == overworldGenerator && generator != null;
    }

    // ABYSS SEAS (#93). Alex's Caves puts its Abyssal Chasm in small patches anywhere under the
    // ocean, by a lookup of its own that answers ahead of the biome source. With it installed, the
    // chasm is a sea type instead: in a sea region that rolled "abyss" every lookup below the sea
    // floor (Alex's Caves' own depth band for the chasm) is the chasm, edge to edge, and in every
    // other sea the lookup is answered here as the source would have, so Alex's Caves never gets to
    // add a patch. Only in seas on the current sea presets: a sea that had chunks before this
    // arrived is pinned to older presets (SeaBook) and keeps Alex's Caves' own placement, so no
    // chasm is cut off at the edge of an old chunk. The shelf, home waters and the land are left
    // alone.
    public static final String ABYSS = "abyss";
    private static final float CHASM_DEPTH = 0.2f;
    private static final ResourceKey<Biome> CHASM = ResourceKey.create(Registries.BIOME,
            ResourceLocation.fromNamespaceAndPath("alexscaves", "abyssal_chasm"));
    // A sea's roll reads its climate, which can come back through the biome source.
    private static final ThreadLocal<Boolean> IN_ABYSS = ThreadLocal.withInitial(() -> false);

    public static Holder<Biome> abyss(Object source, int qx, int qy, int qz, Climate.Sampler sampler) {
        final AtlasGeometry g = WorldgenState.geometry();
        final com.gonk.atlas.roll.SeaRolls seas = WorldgenState.seas();
        final Registry<Biome> reg = biomes;
        if (g == null || seas == null || reg == null || overworldSource == null || IN_ABYSS.get()
                || !ModList.get().isLoaded("alexscaves")) {
            return null;
        }
        final int x = (qx << 2) + 2;
        final int z = (qz << 2) + 2;
        final AtlasGeometry.Sample s = g.sample(x, z);
        if (s.keep() > 0 || !AtlasGeometry.atSea(s)) {
            return null;
        }
        final AtlasGeometry.Sea sea = g.sea(x, z, s);
        if (sea == null || sea.home() || !isOverworldSource(source)) {
            return null;
        }
        final com.gonk.atlas.roll.SeaBook book = seas.book();
        if (book != null && book.indexOf(sea.i(), sea.j()) != book.current()) {
            return null;
        }
        final boolean abyss;
        IN_ABYSS.set(true);
        try {
            abyss = ABYSS.equals(seas.roll(sea).type().id());
        } finally {
            IN_ABYSS.set(false);
        }
        final Climate.TargetPoint target = sampler.sample(qx, qy, qz);
        if (abyss && Climate.unquantizeCoord(target.depth()) >= CHASM_DEPTH) {
            final Holder<Biome> chasm = reg.getHolder(CHASM).orElse(null);
            if (chasm != null) {
                return chasm;
            }
        }
        return original((MultiNoiseBiomeSource) source, target, qx, qy, qz);
    }

    // The biome for this lookup, or null to let the source answer as it always does.
    public static Holder<Biome> resolve(Object source, int qx, int qy, int qz, Climate.Sampler sampler) {
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null || overworldSource == null) {
            return null;
        }
        final AtlasGeometry.Sample s = g.sample((qx << 2) + 2, (qz << 2) + 2);
        if (s.plate() == null || s.d() > 1.05) {
            return null;
        }
        // GREAT RIVERS (#100). Biomes are picked by depth below where the land WOULD have been, so
        // the open air of a river valley cut through high ground reads as deep underground and
        // cave biomes turn up on its banks. Inside the cut, from just under the new ground up, the
        // lookup is made at the surface instead; the channel itself is a river. Judged against the
        // river as if it ran at sea level (see SeaFloor.riverLayout), so under a raised reach the
        // rock between sea level and the bed counts as river too: harmless, and far cheaper.
        final com.gonk.atlas.geo.Rivers.At river = SeaFloor.riverLayout((qx << 2) + 2, (qz << 2) + 2);
        // In and beside the channel the reach goes far deeper: a plunge pool's floor is up to ten
        // blocks under the river's bed, and the layout knows nothing of pools.
        final boolean cut = river != null && isOverworldSource(source) && (qy << 2) >= river.target()
                - (river.target() <= com.gonk.atlas.geo.Rivers.SEA + 6 ? 30 : 12);
        final RegionPresets.Preset preset = rolls.presets().at(s.plate(), s.region());
        final boolean themed = preset != null && !preset.biomes().isEmpty() && isOverworldSource(source);
        if (!cut && !themed) {
            return null;
        }
        Climate.TargetPoint target = sampler.sample(qx, qy, qz);
        if (cut) {
            if (river.channel()) {
                final Registry<Biome> reg = biomes;
                final Holder<Biome> water = reg == null ? null : reg.getHolder(Climate.unquantizeCoord(target.temperature()) < -0.45f
                        ? net.minecraft.world.level.biome.Biomes.FROZEN_RIVER
                        : net.minecraft.world.level.biome.Biomes.RIVER).orElse(null);
                if (water != null) {
                    return water;
                }
            }
            target = new Climate.TargetPoint(target.temperature(), target.humidity(), target.continentalness(),
                    target.erosion(), Math.min(target.depth(), 0L), target.weirdness());
        }
        if (!themed) {
            return original((MultiNoiseBiomeSource) source, target, qx, qy, qz);
        }
        final Built b = built.computeIfAbsent(preset, PresetBiomes::build);
        if (b.list() == null) {
            return cut ? original((MultiNoiseBiomeSource) source, target, qx, qy, qz) : null;
        }
        final Holder<Biome> biome = original((MultiNoiseBiomeSource) source, target, qx, qy, qz);
        final ResourceKey<Biome> key = biome.unwrapKey().orElse(null);
        if (key != null && b.allowed().contains(key)) {
            return biome;
        }
        if (preset.keepWater() && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER))) {
            return biome;
        }
        if (key != null && caves.contains(key)) {
            return biome;
        }
        RegionStats.count("biome swapped for preset " + preset.id());
        return b.list().findValue(target);
    }

    // The overworld's own source, or - with TerraBlender - the copy of it TerraBlender makes for
    // each chunk's biomes, recognised by its parameter list being an overworld one. The nether
    // shares block coordinates with the overworld and must never be touched.
    private static boolean isOverworldSource(Object source) {
        if (source == overworldSource) {
            return true;
        }
        return source instanceof MultiNoiseBiomeSource multi && ModList.get().isLoaded("terrablender")
                && TerraBlenderAccess.tables(((MultiNoiseBiomeSourceAccessor) multi).atlas$parameters()) != null;
    }

    private static Holder<Biome> original(MultiNoiseBiomeSource source, Climate.TargetPoint target, int qx, int qy,
            int qz) {
        final Climate.ParameterList<Holder<Biome>> list = ((MultiNoiseBiomeSourceAccessor) source).atlas$parameters();
        if (ModList.get().isLoaded("terrablender")) {
            final Holder<Biome> b = TerraBlenderAccess.positional(list, target, qx, qy, qz);
            if (b != null) {
                return b;
            }
        }
        return list.findValue(target);
    }

    private static Built build(RegionPresets.Preset preset) {
        final Registry<Biome> reg = biomes;
        final BiomeSource source = overworldSource;
        if (reg == null || source == null) {
            return NONE;
        }
        final Set<Holder<Biome>> possible = source.possibleBiomes();
        final Set<ResourceKey<Biome>> allowed = new HashSet<>();
        for (String entry : preset.biomes()) {
            if (entry.startsWith("#")) {
                final ResourceLocation id = ResourceLocation.tryParse(entry.substring(1));
                if (id == null) {
                    continue;
                }
                reg.getTag(TagKey.create(Registries.BIOME, id)).ifPresent((HolderSet.Named<Biome> set) ->
                        set.forEach(h -> h.unwrapKey().ifPresent(allowed::add)));
            } else {
                final ResourceLocation id = ResourceLocation.tryParse(entry);
                if (id != null && reg.containsKey(id)) {
                    allowed.add(ResourceKey.create(Registries.BIOME, id));
                }
            }
        }
        allowed.removeIf(k -> {
            final boolean ok = reg.getHolder(k).map(possible::contains).orElse(false);
            if (!ok) {
                Atlas.LOGGER.warn("[atlas] preset '{}' allows {}, which the overworld cannot generate - dropped",
                        preset.id(), k.location());
            }
            return !ok;
        });
        if (allowed.isEmpty()) {
            Atlas.LOGGER.warn("[atlas] preset '{}' has no usable biome in its whitelist - its biomes are left alone",
                    preset.id());
            return NONE;
        }
        final List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = new ArrayList<>();
        final Set<ResourceKey<Biome>> placed = new HashSet<>();
        for (Pair<Climate.ParameterPoint, ResourceKey<Biome>> p : points(reg, source)) {
            if (allowed.contains(p.getSecond())) {
                entries.add(Pair.of(p.getFirst(), reg.getHolderOrThrow(p.getSecond())));
                placed.add(p.getSecond());
            }
        }
        // An allowed biome no climate table places (a modded biome added some other way) still
        // gets a share: a slice of the weirdness axis, everywhere else open.
        final List<ResourceKey<Biome>> orphans = new ArrayList<>();
        for (ResourceKey<Biome> k : allowed) {
            if (!placed.contains(k)) {
                orphans.add(k);
            }
        }
        orphans.sort((a, b2) -> a.location().compareTo(b2.location()));
        final Climate.Parameter full = Climate.Parameter.span(-2.0F, 2.0F);
        for (int n = 0; n < orphans.size(); n++) {
            final float lo = -1.0F + 2.0F * n / orphans.size();
            final float hi = -1.0F + 2.0F * (n + 1) / orphans.size();
            entries.add(Pair.of(Climate.parameters(full, full, full, full, Climate.Parameter.point(0.0F),
                    Climate.Parameter.span(lo, hi), 0.0F), reg.getHolderOrThrow(orphans.get(n))));
        }
        Atlas.LOGGER.info("[atlas] preset '{}': {} allowed biomes, {} climate points", preset.id(), allowed.size(),
                entries.size());
        return new Built(Set.copyOf(allowed), new Climate.ParameterList<>(entries));
    }

    // Every climate point the overworld knows: vanilla's list, plus each TerraBlender table's.
    private static synchronized List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points(Registry<Biome> reg,
            BiomeSource source) {
        if (points != null) {
            return points;
        }
        final List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> out = new ArrayList<>();
        if (source instanceof MultiNoiseBiomeSource multi) {
            for (Pair<Climate.ParameterPoint, Holder<Biome>> p
                    : ((MultiNoiseBiomeSourceAccessor) multi).atlas$parameters().values()) {
                p.getSecond().unwrapKey().ifPresent(k -> out.add(Pair.of(p.getFirst(), k)));
            }
        }
        if (ModList.get().isLoaded("terrablender")) {
            out.addAll(TerraBlenderAccess.allPoints(reg));
        }
        // Cave biomes: every point they have sits below the surface (depth range above 0).
        final Set<ResourceKey<Biome>> surface = new HashSet<>();
        final Set<ResourceKey<Biome>> all = new HashSet<>();
        for (Pair<Climate.ParameterPoint, ResourceKey<Biome>> p : out) {
            all.add(p.getSecond());
            if (p.getFirst().depth().min() <= 0) {
                surface.add(p.getSecond());
            }
        }
        all.removeAll(surface);
        caves = Set.copyOf(all);
        Atlas.LOGGER.info("[atlas] {} climate points for region presets, cave biomes kept as generated: {}",
                out.size(), caves);
        points = List.copyOf(out);
        return points;
    }
}
