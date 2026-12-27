package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.gonk.atlas.content.OceanContent;
import com.gonk.atlas.content.TrawlNet;
import com.gonk.atlas.content.TrawlNetBlockEntity;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.SeaDepth;
import com.gonk.atlas.roll.DepthBook;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

// The deep ocean's part of /atlas selftest (#59): the depth plan, hull families, trench pressure,
// the trawl net and Deep Chitin deposits. Generates a strip of chunks across a trench.
final class OceanSelfTest {
    private OceanSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        hulls(out);
        shelf(out);
        final AtlasGeometry g = WorldgenState.geometry();
        final DepthBook book = WorldgenState.depth();
        if (g == null || book == null) {
            out.add("SKIP  sea depth (atlas not running, or seaDepth off)");
            return out;
        }
        try {
            bodies(out, g);
            seaRegions(out, level, g);
            ice(out, level, g, book);
            seabed(out, level, g, book);
            trenchLoot(out, level);
            currents(out, level, g);
        } catch (RuntimeException e) {
            out.add("FAIL  sea bodies exception: " + e);
        }
        final int[] trench = openTrench(level, plan(out, g, book), g, book);
        if (trench == null) {
            out.add("FAIL  no generated open trench water found near the planned trench");
            return out;
        }
        // The trawl and the map test each mark a trench spot, which keeps later maps 96 blocks away;
        // a world that ran the selftest often enough ran out of trench near the test spot. Their
        // marks are dropped afterwards.
        final List<Long> marks = com.gonk.atlas.content.TrenchMaps.all(level);
        try {
            pressure(out, level, trench[0], trench[1]);
            trawl(out, level, trench[0], trench[1]);
            monument(out, level, trench[0], trench[1]);
            trenchMap(out, level, trench[0], trench[1]);
        } catch (RuntimeException e) {
            out.add("FAIL  ocean exception: " + e);
        } finally {
            com.gonk.atlas.content.TrenchMaps.forget(level, marks);
        }
        return out;
    }

    // Ocean currents (#101), over 40,000 blocks square: there are some, none runs faster than the
    // configured speed, and no moving water lies on land, shelf or ice. Then the same along lines
    // 16 blocks apart, where the flow must not jump: a jump would be a current ending in open water.
    private static void currents(List<String> out, ServerLevel level, AtlasGeometry g) {
        if (!com.gonk.atlas.server.CurrentField.enabled()) {
            out.add("SKIP  ocean currents (off)");
            return;
        }
        final double top = com.gonk.atlas.server.CurrentField.speed();
        int sea = 0;
        int moving = 0;
        int wrong = 0;
        double fastest = 0;
        for (int x = -20000; x <= 20000; x += 250) {
            for (int z = -20000; z <= 20000; z += 250) {
                final boolean shut = com.gonk.atlas.server.CurrentField.closed(level.getServer(), g, x, z);
                final double[] f = com.gonk.atlas.server.CurrentField.now(x, z);
                final double v = f == null ? 0 : Math.hypot(f[0], f[1]);
                sea += shut ? 0 : 1;
                fastest = Math.max(fastest, v);
                if (v > 0.02 * top) {
                    moving++;
                    // A thread of ice a few blocks wide does not count (see CurrentField).
                    wrong += shut && com.gonk.atlas.server.CurrentField.solid(level.getServer(), g, x, z) ? 1 : 0;
                }
            }
        }
        out.add(check("ocean currents exist and never exceed their speed (" + moving + " of " + sea
                + " open sea points moving, fastest " + String.format("%.2f", fastest) + ")",
                moving > 0 && moving < sea / 2 && fastest <= top + 1e-6));
        out.add(check("no current touches land, shelf or ice (" + wrong + " of " + moving + " moving points)", wrong == 0));
        int steps = 0;
        int jumps = 0;
        String where = "";
        for (int z = -20000; z <= 20000; z += 2000) {
            double[] last = null;
            for (int x = -20000; x <= 20000; x += 16) {
                final double[] f = com.gonk.atlas.server.CurrentField.now(x, z);
                if (f != null && last != null) {
                    steps++;
                    if (Math.hypot(f[0] - last[0], f[1] - last[1]) > 0.7 * top) {
                        jumps++;
                        where = ", last at " + x + " " + z;
                    }
                }
                last = f;
            }
        }
        out.add(check("currents change smoothly from place to place (" + jumps + " jumps in " + steps + " steps" + where + ")",
                jumps == 0));
    }

    // Bodies of water (#70): every cell's body is rooted at a cell that is its own root, of the same
    // kind, and the root's body lists the cell. Reports how the cells join, and how long it took.
    private static void bodies(List<String> out, AtlasGeometry g) {
        final com.gonk.atlas.geo.SeaBodies b = g.bodies();
        final long t0 = System.nanoTime();
        int cells = 0;
        int bad = 0;
        int largest = 0;
        final java.util.Set<AtlasGeometry.Sea> roots = new java.util.HashSet<>();
        final java.util.Map<com.gonk.atlas.geo.SeaBodies.Kind, Integer> kinds = new java.util.EnumMap<>(
                com.gonk.atlas.geo.SeaBodies.Kind.class);
        for (int i = -12; i <= 12; i++) {
            for (int j = -12; j <= 12; j++) {
                final AtlasGeometry.Sea c = new AtlasGeometry.Sea(i, j);
                final AtlasGeometry.Sea r = b.root(c);
                cells++;
                if (!b.root(r).equals(r) || b.kind(r) != b.kind(c) || !b.members(r).contains(c)) {
                    bad++;
                }
                if (roots.add(r)) {
                    kinds.merge(b.kind(r), 1, Integer::sum);
                    largest = Math.max(largest, b.members(r).size());
                }
            }
        }
        final long ms = (System.nanoTime() - t0) / 1_000_000;
        out.add(check("sea cells join into bodies consistently (" + cells + " cells, " + bad + " wrong)", bad == 0));
        out.add(check("the home cell is a body of its own",
                b.members(new AtlasGeometry.Sea(0, 0)).size() == 1 && b.kind(new AtlasGeometry.Sea(0, 0))
                        == com.gonk.atlas.geo.SeaBodies.Kind.HOME));
        out.add("INFO  " + cells + " sea cells make " + roots.size() + " bodies " + kinds + ", largest " + largest
                + " cells, in " + ms + " ms");
    }

    // Sea regions (#87): in a body of several cells every cell has a name of its own under one
    // shared ocean name; a body of one cell has no ocean line.
    private static void seaRegions(List<String> out, ServerLevel level, AtlasGeometry g) {
        final com.gonk.atlas.geo.SeaBodies b = g.bodies();
        int oceans = 0;
        int wrong = 0;
        int lone = 0;
        int loneWrong = 0;
        String example = "";
        for (int i = -8; i <= 8; i++) {
            for (int j = -8; j <= 8; j++) {
                final AtlasGeometry.Sea c = new AtlasGeometry.Sea(i, j);
                if (c.home() || !b.root(c).equals(c)) {
                    continue;
                }
                final List<AtlasGeometry.Sea> members = b.members(c);
                if (members.size() < 2) {
                    lone++;
                    final var info = com.gonk.atlas.server.RegionInfoService.generatedSea(level.getServer(), c);
                    if (!info.continent().isEmpty() || info.name().isEmpty()) {
                        loneWrong++;
                    }
                    continue;
                }
                oceans++;
                final java.util.Set<String> names = new java.util.HashSet<>();
                final java.util.Set<String> ocean = new java.util.HashSet<>();
                for (AtlasGeometry.Sea m : members) {
                    final var info = com.gonk.atlas.server.RegionInfoService.generatedSea(level.getServer(), m);
                    names.add(info.name());
                    ocean.add(info.continent());
                }
                if (names.size() != members.size() || ocean.size() != 1 || ocean.contains("") || names.containsAll(ocean)) {
                    wrong++;
                } else if (example.isEmpty()) {
                    example = ocean.iterator().next() + " holds " + names;
                }
            }
        }
        out.add(check("every sea region in an ocean has its own name under one ocean name (" + oceans + " oceans, "
                + wrong + " wrong)", oceans > 0 && wrong == 0));
        out.add(check("a sea on its own has a name and no ocean (" + lone + " seas, " + loneWrong + " wrong)",
                loneWrong == 0));
        out.add("INFO  " + example);
        // Trenches in any deep sea (#94): how much of the deep water outside the trench seas is
        // trench floor under the new rule, and how many of those seas have any.
        final com.gonk.atlas.roll.DepthBook book = com.gonk.atlas.world.WorldgenState.depth();
        if (book == null) {
            return;
        }
        int deep = 0;
        int trench = 0;
        final java.util.Set<AtlasGeometry.Sea> seas = new java.util.HashSet<>();
        final java.util.Set<AtlasGeometry.Sea> withTrench = new java.util.HashSet<>();
        for (int x = -90000; x <= 90000; x += 1100) {
            for (int z = -90000; z <= 90000; z += 1100) {
                final AtlasGeometry.Sea sea = g.sea(x, z);
                if (sea == null || sea.home() || !book.deepens(sea) || !book.trenchAnywhere(sea)
                        || SeaDepth.hasTrench(g, sea)) {
                    continue;
                }
                final double y = SeaDepth.floor(g, x, z, book::deepens, book::steep, book::trenchAnywhere);
                if (y == SeaDepth.NONE || y > 10) {
                    continue;
                }
                deep++;
                seas.add(sea);
                if (y < -30) {
                    trench++;
                    withTrench.add(sea);
                }
            }
        }
        out.add(check("deep seas that are not trench seas can have trenches (" + withTrench.size() + " of " + seas.size()
                + " seas)", seas.isEmpty() || !withTrench.isEmpty()));
        out.add(String.format("INFO  trench floor outside trench seas: %d of %d deep points (%.2f%%)", trench, deep,
                deep == 0 ? 0 : 100.0 * trench / deep));
    }

    // Less ice at sea (#70): the bend keeps its ends, and how much fresh sea water is now frozen.
    private static void ice(List<String> out, ServerLevel level, AtlasGeometry g, DepthBook book) {
        out.add(check("sea ice bend keeps -1, moves -0.95 to -0.45 and leaves -0.15 up alone",
                Math.abs(com.gonk.atlas.world.SeaIce.bend(-1) + 1) < 1e-9
                        && Math.abs(com.gonk.atlas.world.SeaIce.bend(-0.95) + 0.45) < 1e-9
                        && Math.abs(com.gonk.atlas.world.SeaIce.bend(-0.15) + 0.15) < 1e-9));
        final var sampler = level.getChunkSource().randomState().sampler();
        int sea = 0;
        int frozen = 0;
        int wasFrozen = 0;
        for (int x = -80000; x <= 80000; x += 1600) {
            for (int z = -80000; z <= 80000; z += 1600) {
                final AtlasGeometry.Sample s = g.sample(x, z);
                final AtlasGeometry.Sea cell = g.seaCellAt(x, z);
                if (g.sea(x, z, s) == null || cell.home() || book.settled(cell.i(), cell.j())) {
                    continue;
                }
                sea++;
                final float t = net.minecraft.world.level.biome.Climate.unquantizeCoord(sampler.sample(
                        net.minecraft.core.QuartPos.fromBlock(x), net.minecraft.core.QuartPos.fromBlock(level.getSeaLevel()),
                        net.minecraft.core.QuartPos.fromBlock(z)).temperature());
                frozen += t < -0.45f ? 1 : 0;
                // What vanilla's noise was there: the bend undone.
                wasFrozen += t < com.gonk.atlas.world.SeaIce.bend(-0.45) ? 1 : 0;
            }
        }
        out.add(String.format("INFO  frozen water in fresh seas: %d of %d points (%.1f%%, %.1f%% before)", frozen, sea,
                sea == 0 ? 0 : 100.0 * frozen / sea, sea == 0 ? 0 : 100.0 * wasFrozen / sea));
    }

    // Seabeds (#70): a fresh sea with a bed generates its floor in that block. Only a chunk this
    // run generates is judged: one already on disk was made by whichever build made it, and a test
    // world kept across versions holds chunks from builds that never shipped.
    private static void seabed(List<String> out, ServerLevel level, AtlasGeometry g, DepthBook book) {
        for (int i = 4; i <= 14; i++) {
            for (int j = -14; j <= 14; j++) {
                final var bed = com.gonk.atlas.world.SeaBed.roll(g.seed, i, j);
                if (bed.id().isEmpty() || book.settled(i, j)) {
                    continue;
                }
                final double[] a = g.seaAnchor(i, j);
                final AtlasGeometry.Sea sea = g.sea(a[0], a[1]);
                if (sea == null || sea.i() != i || sea.j() != j) {
                    continue;
                }
                final net.minecraft.world.level.ChunkPos at = new net.minecraft.world.level.ChunkPos(
                        ((int) a[0]) >> 4, ((int) a[1]) >> 4);
                if (level.hasChunk(at.x, at.z)
                        || level.getChunkSource().chunkMap.read(at).join().isPresent()) {
                    continue;
                }
                final ChunkAccess chunk = level.getChunk(at.x, at.z);
                // A structure brings its own floor: a ruined portal's netherrack once covered over half
                // of a calcite bed that was laid as it should be. Judge the next sea instead.
                if (chunk.hasAnyStructureReferences()) {
                    continue;
                }
                int match = 0;
                int columns = 0;
                final java.util.Map<String, Integer> tops = new java.util.TreeMap<>();
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        final int x = chunk.getPos().getMinBlockX() + dx;
                        final int z = chunk.getPos().getMinBlockZ() + dz;
                        final int y = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, dx, dz) - 1;
                        final var top = chunk.getBlockState(new BlockPos(x, y, z));
                        columns++;
                        final String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(top.getBlock())
                                .toString();
                        match += id.equals(bed.id()) ? 1 : 0;
                        tops.merge(id.replace("minecraft:", ""), 1, Integer::sum);
                    }
                }
                out.add(check("sea " + i + "," + j + " (chunk " + chunk.getPos().x + "," + chunk.getPos().z + ") has a "
                        + bed.name().toLowerCase() + " seabed (" + match + " of "
                        + columns + " columns" + (match * 2 >= columns ? "" : "; floor here " + tops) + ")",
                        match * 2 >= columns));
                return;
            }
        }
        out.add("SKIP  seabed: no sea with a bed and no chunk yet found to test");
    }

    // Trench loot (#70): ordinary chests never hold the best gear; hoards do.
    private static void trenchLoot(List<String> out, ServerLevel level) {
        final int[] plain = best(level, "chests/trench_treasure", 300);
        final int[] hoard = best(level, "chests/trench_hoard", 300);
        out.add(check("300 ordinary trench chests: no trident, diamond gear or mending (" + plain[0] + " tridents, "
                + plain[1] + " diamond gear, " + plain[2] + " mending)", plain[0] + plain[1] + plain[2] == 0));
        out.add(check("300 hoards hold tridents and diamond gear (" + hoard[0] + " tridents, " + hoard[1]
                + " diamond gear, " + hoard[2] + " mending)", hoard[0] > 0 && hoard[1] > 0));
    }

    // {tridents, diamond gear, items or books with mending} over `n` rolls of a chest table.
    private static int[] best(ServerLevel level, String table, int n) {
        final var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE,
                ResourceLocation.fromNamespaceAndPath(com.gonk.atlas.Atlas.MODID, table));
        final var loot = level.getServer().reloadableRegistries().getLootTable(key);
        final var mending = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getHolderOrThrow(net.minecraft.world.item.enchantment.Enchantments.MENDING);
        final int[] found = new int[3];
        for (int k = 0; k < n; k++) {
            final var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, Vec3.ZERO)
                    .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.CHEST);
            for (var stack : loot.getRandomItems(params)) {
                final String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
                found[0] += id.equals("trident") ? 1 : 0;
                found[1] += id.startsWith("diamond_") ? 1 : 0;
                final var ench = net.minecraft.world.item.enchantment.EnchantmentHelper.getEnchantmentsForCrafting(stack);
                found[2] += ench.getLevel(mending) > 0 ? 1 : 0;
            }
        }
        return found;
    }

    // The shelf (#63): walking out from continents in eight directions, how far past the last land
    // the first sea is. A few hundred blocks at most, on islets and the biggest continents alike.
    private static void shelf(List<String> out) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return;
        }
        int walks = 0;
        int worst = 0;
        final List<Integer> gaps = new ArrayList<>();
        String worstAt = "";
        for (int i = -4; i <= 4; i++) {
            for (int j = -4; j <= 4; j++) {
                final AtlasGeometry.Plate plate = g.plate(i, j);
                if (!plate.exists()) {
                    continue;
                }
                for (int k = 0; k < 8; k++) {
                    final double ax = Math.cos(k * Math.PI / 4);
                    final double az = Math.sin(k * Math.PI / 4);
                    double coast = Double.NaN;
                    for (int r = 0; r < 12000; r += 8) {
                        final double x = plate.cx() + ax * r;
                        final double z = plate.cz() + az * r;
                        final AtlasGeometry.Sample s = g.sample(x, z);
                        if (s.land()) {
                            coast = r;
                        } else if (!Double.isNaN(coast) && g.sea(x, z, s) != null) {
                            final int gap = (int) (r - coast);
                            walks++;
                            gaps.add(gap);
                            if (gap > worst) {
                                worst = gap;
                                final double cx = plate.cx() + ax * coast;
                                final double cz = plate.cz() + az * coast;
                                final AtlasGeometry.Sample c = g.sample(cx + ax * 16, cz + az * 16);
                                worstAt = String.format("%.0f %.0f; plate %d,%d a %.0f b %.0f seaD %.3f; past coast"
                                        + " d %.3f edge %.3f plate %s", x, z, i, j, plate.a(), plate.b(),
                                        AtlasGeometry.seaD(plate), c.d(), c.edge(),
                                        c.plate() == null ? "none" : c.plate().i() + "," + c.plate().j());
                            }
                            break;
                        }
                    }
                }
            }
        }
        java.util.Collections.sort(gaps);
        final int median = gaps.isEmpty() ? 0 : gaps.get(gaps.size() / 2);
        // Measured along rays from the continent's centre, which overstate the shelf where a ray
        // meets the coast at a slant; the straight-out distance is shorter.
        out.add((walks > 0 && worst < 1000 ? "PASS  " : "FAIL  ") + "seas start near the coast: median shelf "
                + median + " blocks, widest " + worst + " over " + walks + " walks (at " + worstAt + ")");
    }

    private static void hulls(List<String> out) {
        final Object[][] cases = {
                {"minecraft:oak_planks", SoundType.WOOD, HullTiers.Tier.WOOD},
                {"minecraft:spruce_log", SoundType.WOOD, HullTiers.Tier.WOOD},
                {"minecraft:stone_bricks", SoundType.STONE, HullTiers.Tier.STONE},
                {"minecraft:polished_deepslate", SoundType.POLISHED_DEEPSLATE, HullTiers.Tier.STONE},
                {"minecraft:iron_block", SoundType.METAL, HullTiers.Tier.IRON},
                {"create:industrial_iron_block", SoundType.NETHERITE_BLOCK, HullTiers.Tier.IRON},
                {"minecraft:cut_copper", SoundType.COPPER, HullTiers.Tier.IRON},
                {"create_submarine:iron_pressurizer", SoundType.GLASS, HullTiers.Tier.IRON},
                {"minecraft:obsidian", SoundType.STONE, HullTiers.Tier.ABYSSAL},
                {"minecraft:netherite_block", SoundType.NETHERITE_BLOCK, HullTiers.Tier.ABYSSAL},
                {"atlas:reinforced_hull_plate", SoundType.METAL, HullTiers.Tier.ABYSSAL},
                {"atlas:reinforced_glass", SoundType.GLASS, HullTiers.Tier.ABYSSAL},
                {"atlas:abyssal_lamp", SoundType.GLASS, HullTiers.Tier.ABYSSAL},
                {"atlas:trawl_net", SoundType.WOOL, null},
                {"minecraft:glass", SoundType.GLASS, null},
                {"create_submarine:ballast_tank", SoundType.METAL, null}};
        final List<String> wrong = new ArrayList<>();
        for (Object[] c : cases) {
            final HullTiers.Tier got = HullTiers.classify(ResourceLocation.parse((String) c[0]), (SoundType) c[1]);
            if (got != c[2]) {
                wrong.add(c[0] + "=" + got);
            }
        }
        out.add(check("hull families (" + cases.length + " blocks)" + (wrong.isEmpty() ? "" : ": " + wrong),
                wrong.isEmpty()));
        deepSeas(out);
        out.add(check("trench needs the abyssal family", HullTiers.Tier.IRON.depth <= Pressure.CRUSH_DEPTH + 5
                && HullTiers.Tier.ABYSSAL.depth > 115 && HullTiers.Tier.STONE.depth >= 40));
    }

    // The Deep Seas hook itself (HullStrengthMixin), when Deep Seas is installed: its own lookup must
    // answer with the family's depth, and leave a block in no family to its own config.
    private static void deepSeas(List<String> out) {
        final Class<?> cfg;
        try {
            cfg = Class.forName("com.maxenonyme.createsubmarine.submarine.config.HullStrengthConfig");
        } catch (ClassNotFoundException e) {
            out.add("SKIP  Deep Seas hull hook (Deep Seas not installed)");
            return;
        }
        try {
            final var get = cfg.getMethod("getFor", net.minecraft.world.level.block.state.BlockState.class);
            final java.util.function.Function<net.minecraft.world.level.block.Block, Integer> depth = b -> {
                try {
                    final Object opt = get.invoke(null, b.defaultBlockState());
                    final Object prop = ((java.util.Optional<?>) opt).orElse(null);
                    return prop == null ? -1 : (Integer) prop.getClass().getMethod("maxWaterDepth").invoke(prop);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            };
            final int planks = depth.apply(Blocks.OAK_PLANKS);
            final int iron = depth.apply(Blocks.IRON_BLOCK);
            final int bars = depth.apply(Blocks.IRON_BARS);
            final int plate = depth.apply(OceanContent.REINFORCED_HULL_PLATE.get());
            out.add(check("Deep Seas reads the families (planks " + planks + ", iron block " + iron + ", iron bars "
                    + bars + ", hull plate " + plate + ")", planks == HullTiers.Tier.WOOD.depth
                    && iron == HullTiers.Tier.IRON.depth && bars == HullTiers.Tier.IRON.depth
                    && plate == HullTiers.Tier.ABYSSAL.depth));
        } catch (ReflectiveOperationException | RuntimeException e) {
            out.add("FAIL  Deep Seas hull hook: " + e);
        }
    }

    // Returns a trench column {x, z} near spawn, or null.
    private static int[] plan(List<String> out, AtlasGeometry g, DepthBook book) {
        int cut = 0;
        int trenches = 0;
        int misplaced = 0;
        int walls = 0;
        double steepest = 0;
        double ravine = 0;
        final List<String> ravines = new ArrayList<>();
        int[] found = null;
        for (int x = -40000; x <= 40000; x += 800) {
            for (int z = -40000; z <= 40000; z += 800) {
                final var s = g.sample(x, z);
                final var sea = g.sea(x, z, s);
                final double y = SeaDepth.floor(g, x, z, book::deepens, book::steep, book::trenchAnywhere);
                if (y == SeaDepth.NONE) {
                    continue;
                }
                cut++;
                if (sea == null || sea.home() || !book.deepens(sea) || y < SeaDepth.LOWEST || (s.plate() != null
                        && s.d() < 1.35)) {
                    misplaced++;
                }
                if (y < -30) {
                    trenches++;
                    if (sea != null && book.steep(sea) && ravines.size() < 6 && Math.abs(x) + Math.abs(z) > 30000) {
                        ravines.add(x + " " + z);
                    }
                    if (found == null || Math.abs(x) + Math.abs(z) < Math.abs(found[0]) + Math.abs(found[1])) {
                        found = new int[] {x, z};
                    }
                }
                // Neighbouring columns: never a wall, except a trench's ravine walls (#64), which
                // are meant to be steep and are measured on their own.
                final double ny = SeaDepth.floor(g, x + 4, z, book::deepens, book::steep, book::trenchAnywhere);
                final double step = Math.abs((ny == SeaDepth.NONE ? 120 : ny) - Math.min(120, y));
                if (Math.min(y, ny) < -16) {
                    ravine = Math.max(ravine, step);
                } else {
                    steepest = Math.max(steepest, step);
                    walls += step > 16 ? 1 : 0;
                }
            }
        }
        out.add(check("sea depth only in unexplored seas away from land (" + cut + " cut points)",
                cut > 0 && misplaced == 0));
        out.add(check("trenches exist (" + trenches + " points)", trenches > 0));
        out.add(check(String.format("no cliffs in the cut floor outside trenches (steepest %.1f blocks per 4)",
                steepest), walls == 0));
        out.add(String.format("INFO  trench walls drop up to %.1f blocks per 4 on the 800-block grid", ravine));
        out.add("INFO  ravine trench points far out: " + String.join(", ", ravines));
        if (found == null) {
            return null;
        }
        // Walk to the trench's deepest nearby column.
        int bx = found[0];
        int bz = found[1];
        double best = SeaDepth.floor(g, bx, bz, book::deepens, book::steep, book::trenchAnywhere);
        for (int dx = -300; dx <= 300; dx += 20) {
            for (int dz = -300; dz <= 300; dz += 20) {
                final double y = SeaDepth.floor(g, found[0] + dx, found[1] + dz, book::deepens, book::steep, book::trenchAnywhere);
                if (y < best) {
                    best = y;
                    bx = found[0] + dx;
                    bz = found[1] + dz;
                }
            }
        }
        out.add("INFO  trench used for the tests: " + bx + " " + bz + String.format(" (planned floor %.0f)", best));
        return new int[] {bx, bz};
    }

    // From the planned trench, the first column within a few hundred blocks that really generated
    // as deep, open water (a frozen sea's iceberg or an old chunk would read as a high floor).
    private static int[] openTrench(ServerLevel level, int[] planned, AtlasGeometry g, DepthBook book) {
        if (planned == null) {
            return null;
        }
        for (int r = 0; r <= 600; r += 40) {
            for (int a = 0; a < (r == 0 ? 1 : 8); a++) {
                final int x = planned[0] + (int) Math.round(r * Math.cos(a * Math.PI / 4));
                final int z = planned[1] + (int) Math.round(r * Math.sin(a * Math.PI / 4));
                if (SeaDepth.floor(g, x, z, book::deepens, book::steep, book::trenchAnywhere) > -30) {
                    continue;
                }
                level.getChunk(x >> 4, z >> 4);
                final int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
                final boolean open = level.getFluidState(new BlockPos(x, level.getSeaLevel() - 1, z))
                        .is(net.minecraft.tags.FluidTags.WATER);
                if (open && level.getSeaLevel() - floor > Pressure.CRUSH_DEPTH + 3) {
                    return new int[] {x, z};
                }
            }
        }
        return null;
    }

    private static void pressure(List<String> out, ServerLevel level, int x, int z) {
        level.getChunk(x >> 4, z >> 4);
        final int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
        out.add(check("trench generated with water to Y " + floor + " (" + (level.getSeaLevel() - floor)
                + " deep)", level.getSeaLevel() - floor > Pressure.CRUSH_DEPTH + 3));
        final FakePlayer p = SelfTest.fakePlayer(level, "atlas_selftest_deep");
        final RegionTicker.State s = new RegionTicker.State();
        p.setHealth(p.getMaxHealth());
        p.moveTo(x + 0.5, floor + 1, z + 0.5, 0, 0);
        p.baseTick();
        final int above = Pressure.waterAbove(level, p);
        Pressure.tick(p, level, s);
        // A fake player is immune to damage, so the check is that pressure struck, not the health.
        out.add(check("trench pressure strikes a swimmer without a helmet (" + above + " water above)",
                s.pressure == 1 && s.hurtThisSecond));
        p.setHealth(p.getMaxHealth());
        s.pressure = 0;
        p.moveTo(x + 0.5, level.getSeaLevel() - 40, z + 0.5, 0, 0);
        p.baseTick();
        Pressure.tick(p, level, s);
        out.add(check("no pressure 40 blocks down", s.pressure == 0));
        // A crew inside a sunken vehicle (only when the test world has one, e.g. a hollow iron box
        // made with /sable assemble and left on a trench floor).
        final BlockPos hull = net.neoforged.fml.ModList.get().isLoaded("sable") ? HookSableTest.sunkenHull(level) : null;
        if (hull == null) {
            out.add("SKIP  crew in a sunken hull (no vehicle under trench water in this world)");
        } else {
            s.pressure = 0;
            p.moveTo(hull.getX() + 0.5, hull.getY(), hull.getZ() + 0.5, 0, 0);
            Pressure.tick(p, level, s);
            out.add(check("no pressure inside a sunken hull at " + hull.toShortString() + " ("
                    + Pressure.waterAbove(level, hull) + " water above)", s.pressure == 0));
        }
        // Not discarded: the factory hands this same player to the next run (SelfTest.fakePlayer),
        // and a discarded one stays dead. It was never added to the level, so there is nothing to remove.
    }

    private static void trawl(List<String> out, ServerLevel level, int x, int z) {
        final BlockPos netAt = new BlockPos(x, level.getSeaLevel() - 3, z);
        level.setBlockAndUpdate(netAt, OceanContent.TRAWL_NET.get().defaultBlockState());
        if (!(level.getBlockEntity(netAt) instanceof TrawlNetBlockEntity be)) {
            out.add("FAIL  trawl net placed without its block entity");
            return;
        }
        final UUID vehicle = UUID.randomUUID();
        int caught = 0;
        int chitin = 0;
        int chunks = 0;
        // 60 seconds at 30 blocks a second along a straight line: 1,800 blocks of fresh water.
        for (int i = 0; i <= 60; i++) {
            final int px = x - 900 + i * 30;
            final ChunkAccess chunk = level.getChunk(px >> 4, z >> 4);
            caught += TrawlNet.step(level, vehicle, netAt, new Vec3(px + 0.5, level.getSeaLevel() - 3, z + 0.5), be,
                    level.getGameTime() + i * 20L);
            chunks++;
            chitin += countChitin(level, chunk);
            if (be.full()) {
                for (int k = 0; k < be.getContainerSize(); k++) {
                    be.setItem(k, net.minecraft.world.item.ItemStack.EMPTY);
                }
            }
        }
        // Five faces at 0.001 a block is about 9, and at 30 blocks a second the 8-second wait allows 7 or 8.
        out.add(check("trawl net catches over 1,800 fresh blocks (" + caught + ", about 7 expected)",
                caught >= 2 && caught <= 9));
        int again = 0;
        for (int i = 60; i >= 0; i--) {
            final int px = x - 900 + i * 30;
            again += TrawlNet.step(level, vehicle, netAt, new Vec3(px + 0.5, level.getSeaLevel() - 3, z + 0.5), be,
                    level.getGameTime() + (121 - i) * 20L);
        }
        // A net whose only open faces look at air (on deck, #84) catches nothing in fresh water.
        int dry = 0;
        final UUID deck = UUID.randomUUID();
        for (int i = 0; i <= 20; i++) {
            final Vec3 at = new Vec3(x - 900 + i * 30 + 0.5, level.getSeaLevel() - 3, z + 40.5);
            dry += TrawlNet.step(level, deck, netAt, at, be, level.getGameTime() + i * 20L,
                    List.of(new Vec3(at.x, level.getSeaLevel() + 4, at.z)));
        }
        out.add(check("trawl net with no face in the water catches nothing (" + dry + ")", dry == 0));
        // One wet face against six over the same length of fresh water, slow enough (5 blocks a
        // second) that the wait between catches never binds: six faces count as five, five times one face.
        final int[] byFaces = new int[2];
        for (int run = 0; run < 2; run++) {
            final UUID boat = UUID.randomUUID();
            for (int i = 0; i <= 2000; i++) {
                final Vec3 at = new Vec3(x - 900 + i * 5 % 1800 + 0.5, level.getSeaLevel() - 3, z + 80.5 + 40 * run + 33 * (i * 5 / 1800));
                final List<Vec3> faces = new java.util.ArrayList<>();
                for (int f = 0; f < (run == 0 ? 1 : 6); f++) {
                    faces.add(at);
                }
                level.getChunk(((int) at.x) >> 4, ((int) at.z) >> 4);
                byFaces[run] += TrawlNet.step(level, boat, netAt, at, be, level.getGameTime() + i * 20L, faces);
                for (int k = 0; k < be.getContainerSize(); k++) {
                    be.setItem(k, net.minecraft.world.item.ItemStack.EMPTY);
                }
            }
        }
        // Two nets aboard one vehicle are each their own catch (#84): the second net, over the
        // same water as the first, lands its own.
        final UUID pair = UUID.randomUUID();
        final int[] each = new int[2];
        for (int i = 0; i <= 60; i++) {
            final Vec3 at = new Vec3(x - 900 + i * 30 + 0.5, level.getSeaLevel() - 3, z - 40.5);
            level.getChunk(((int) at.x) >> 4, ((int) at.z) >> 4);
            for (int n = 0; n < 2; n++) {
                each[n] += TrawlNet.step(level, pair, netAt.above(n * 8), at, be, level.getGameTime() + i * 20L);
            }
            for (int k = 0; k < be.getContainerSize(); k++) {
                be.setItem(k, net.minecraft.world.item.ItemStack.EMPTY);
            }
        }
        out.add(check("two nets on one vehicle both catch (" + each[0] + " and " + each[1] + ")",
                each[0] >= 2 && each[1] >= 2));
        out.add(check("six wet faces catch more than one (" + byFaces[0] + " against " + byFaces[1] + ")",
                byFaces[0] >= 4 && byFaces[0] <= 14 && byFaces[1] > byFaces[0] * 3));
        out.add(check("trawl net catches nothing in water it just trawled (" + again + ")", again == 0));
        for (int k = 0; k < be.getContainerSize(); k++) {
            be.setItem(k, net.minecraft.world.item.ItemStack.EMPTY);
        }
        level.setBlockAndUpdate(netAt, Blocks.WATER.defaultBlockState());
        out.add((chitin > 0 ? "PASS  " : "INFO  ") + "Deep Chitin ore in " + chunks + " deep chunks: " + chitin
                + " blocks");
    }

    // Ocean monuments sit on the deep floor (#65): a monument's footprint over the trench is moved
    // down to just above its highest floor; one on the starter continent's land stays at Y 39.
    private static void monument(List<String> out, ServerLevel level, int x, int z) {
        final net.minecraft.world.level.levelgen.structure.BoundingBox box = new net.minecraft.world.level.levelgen
                .structure.BoundingBox(x - 29, com.gonk.atlas.world.MonumentDepth.BASE, z - 29, x + 28, 61, z + 28);
        final int dy = com.gonk.atlas.world.MonumentDepth.shift(box);
        double high = Double.NEGATIVE_INFINITY;
        for (int i = -29; i <= 28; i += 4) {
            for (int j = -29; j <= 28; j += 4) {
                high = Math.max(high, com.gonk.atlas.world.SeaFloor.at(x + i, z + j));
            }
        }
        final int base = com.gonk.atlas.world.MonumentDepth.BASE + dy;
        out.add(check(String.format("a monument over deep water sinks to Y %d (highest floor under it %.0f)", base, high),
                // The sink samples a coarser grid than this, which on a ravine wall can sit several
                // blocks off the finer one's highest point.
                dy < 0 && base >= high && base <= high + 12));
        final net.minecraft.world.level.levelgen.structure.BoundingBox home = new net.minecraft.world.level.levelgen
                .structure.BoundingBox(-29, com.gonk.atlas.world.MonumentDepth.BASE, -29, 28, 61, 28);
        out.add(check("a monument footprint at the origin stays put",
                com.gonk.atlas.world.MonumentDepth.shift(home) == 0));
    }

    // Trench maps (#66): a map made near the trench points at deep water, and its cache is laid
    // at the X once the chunk there is loaded.
    private static void trenchMap(List<String> out, ServerLevel level, int x, int z) {
        final long t0 = System.nanoTime();
        final net.minecraft.world.item.ItemStack map = com.gonk.atlas.content.TrenchMaps.make(level,
                new BlockPos(x, level.getSeaLevel(), z), level.getRandom());
        final long ms = (System.nanoTime() - t0) / 1_000_000;
        if (map.isEmpty()) {
            out.add("FAIL  no trench map from beside a trench (" + ms + " ms)");
            return;
        }
        out.add(check("trench map made in " + ms + " ms", ms < 250));
        final int[] before = com.gonk.atlas.content.TrenchMaps.counts(level);
        // Load every waiting spot's chunk so its cache is laid now.
        final var marks = com.gonk.atlas.content.TrenchMaps.waiting(level);
        for (BlockPos spot : marks) {
            level.getChunk(spot.getX() >> 4, spot.getZ() >> 4);
        }
        final int laid = com.gonk.atlas.content.TrenchMaps.lay(level);
        int chests = 0;
        int deepest = Integer.MAX_VALUE;
        for (BlockPos spot : marks) {
            final BlockPos floor = com.gonk.atlas.content.TrenchMaps.seabed(level, spot);
            deepest = Math.min(deepest, level.getSeaLevel() - floor.getY());
            for (BlockPos p : BlockPos.betweenClosed(floor.offset(-1, -2, -1), floor.offset(1, 1, 1))) {
                if (level.getBlockState(p).is(Blocks.CHEST)) {
                    chests++;
                    break;
                }
            }
        }
        out.add(check("trench map caches laid at the X (" + laid + " of " + before[0] + " waiting, " + chests
                + " chests, shallowest " + deepest + " deep)", laid == before[0] && chests == marks.size()
                        && deepest >= com.gonk.atlas.content.TrenchFeature.TRENCH_WATER - 10));
    }

    private static int countChitin(ServerLevel level, ChunkAccess chunk) {
        int n = 0;
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        final int x0 = chunk.getPos().getMinBlockX();
        final int z0 = chunk.getPos().getMinBlockZ();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                final int top = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, dx, dz);
                for (int y = top - 3; y <= top; y++) {
                    if (chunk.getBlockState(p.set(x0 + dx, y, z0 + dz)).is(OceanContent.DEEP_CHITIN_ORE.get())) {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    private static String check(String what, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + what;
    }
}
