package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.net.RegionInfo;
import com.gonk.atlas.world.TerraBlenderLayout;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// /atlas here              the region you are standing in (anyone)
// /atlas at <x> <z>        the region at a position (anyone)
// /atlas reach             your farthest point from the middle, the ten farthest players and the
//                          first across each frontier line (anyone, #132)
// /atlas survey <radius>   ore, log and wild-plant blocks in the chunks around you, generating
//                          them (operators) - the way to check a region's rolls actually show up
// /atlas presets <plates>  every region near the origin that rolled a region preset (operators)
// /atlas stats             what the plant and tree gates decided since start (operators)
// /atlas biomes [x z]      every biome on the region's land, by share (operators) - how mixed a
//                          region is, and which TerraBlender layout it was given
// /atlas rename continent <x z> <name>         rename the continent / region at a position
// /atlas rename region <x z> <name>            (operators; "~ ~" is where you stand). Stored per
// /atlas rename reset continent|region <x z>   world, shown to everyone at once; reset brings
//                                              back the generated name
// /atlas rename sea <x z> <name>, /atlas rename reset sea <x z>   the same for the sea there (#58)
// /atlas names log|revert|bar|allow   who named what, and what to do about it (#146; NameCommand)
// /atlas seas <cells>      every sea within that many sea cells of the origin, with its type, and
//                          how many of each type turned up (operators)
public final class AtlasCommand {
    private AtlasCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        final CommandDispatcher<CommandSourceStack> d = event.getDispatcher();
        d.register(Commands.literal("atlas")
                .then(Commands.literal("here").executes(c -> describe(c,
                        (int) c.getSource().getPosition().x, (int) c.getSource().getPosition().z)))
                .then(Commands.literal("at")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(c -> describe(c, IntegerArgumentType.getInteger(c, "x"),
                                                IntegerArgumentType.getInteger(c, "z"))))))
                .then(Commands.literal("reach").executes(AtlasCommand::reach))
                .then(Commands.literal("list").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("plates", IntegerArgumentType.integer(0, 4))
                                .executes(c -> list(c, IntegerArgumentType.getInteger(c, "plates")))))
                .then(Commands.literal("presets").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("plates", IntegerArgumentType.integer(0, 12))
                                .executes(c -> presets(c, IntegerArgumentType.getInteger(c, "plates")))))
                .then(Commands.literal("rename").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("continent")
                                .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(c -> rename(c, true,
                                                        StringArgumentType.getString(c, "name"))))))
                        .then(Commands.literal("region")
                                .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(c -> rename(c, false,
                                                        StringArgumentType.getString(c, "name"))))))
                        .then(Commands.literal("sea")
                                .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(c -> renameSea(c, StringArgumentType.getString(c, "name"))))))
                        .then(Commands.literal("ocean")
                                .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(c -> renameSea(c, StringArgumentType.getString(c, "name"),
                                                        true)))))
                        .then(Commands.literal("reset")
                                .then(Commands.literal("sea")
                                        .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                                .executes(c -> renameSea(c, null))))
                                .then(Commands.literal("ocean")
                                        .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                                .executes(c -> renameSea(c, null, true))))
                                .then(Commands.literal("continent")
                                        .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                                .executes(c -> rename(c, true, null))))
                                .then(Commands.literal("region")
                                        .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                                .executes(c -> rename(c, false, null))))))
                .then(NameCommand.tree())
                .then(Commands.literal("seamap").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(2000, 200000))
                                .then(Commands.argument("layout", IntegerArgumentType.integer(1, 2))
                                        .executes(c -> seaMap(c, IntegerArgumentType.getInteger(c, "radius"),
                                                IntegerArgumentType.getInteger(c, "layout"))))))
                .then(Commands.literal("current").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(c -> current(c, IntegerArgumentType.getInteger(c, "x"),
                                                IntegerArgumentType.getInteger(c, "z"))))))
                .then(Commands.literal("currentmap").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(500, 60000))
                                                .executes(c -> currentMap(c, IntegerArgumentType.getInteger(c, "x"),
                                                        IntegerArgumentType.getInteger(c, "z"),
                                                        IntegerArgumentType.getInteger(c, "radius")))))))
                .then(Commands.literal("rivermap").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(500, 60000))
                                                .executes(c -> riverMap(c, IntegerArgumentType.getInteger(c, "x"),
                                                        IntegerArgumentType.getInteger(c, "z"),
                                                        IntegerArgumentType.getInteger(c, "radius")))))))
                .then(Commands.literal("seas").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("cells", IntegerArgumentType.integer(0, 12))
                                .executes(c -> seas(c, IntegerArgumentType.getInteger(c, "cells")))))
                .then(Commands.literal("pressure").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("pos", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                .executes(c -> {
                                    final BlockPos at = net.minecraft.commands.arguments.coordinates.BlockPosArgument
                                            .getLoadedBlockPos(c, "pos");
                                    final int n = com.gonk.atlas.effects.Pressure.waterAbove(c.getSource().getLevel(), at);
                                    c.getSource().sendSuccess(() -> Component.literal(n + " blocks of water above "
                                            + at.toShortString() + (n > com.gonk.atlas.effects.Pressure.CRUSH_DEPTH
                                                    ? " - a swimmer here is crushed" : "")), false);
                                    return n;
                                })))
                .then(Commands.literal("nets").requires(s -> s.hasPermission(2))
                        .executes(c -> {
                            final List<String> nets = com.gonk.atlas.content.TrawlNet.seen();
                            final String text = nets.isEmpty() ? "No trawl nets aboard any loaded vehicle"
                                    : "Trawl nets:\n  " + String.join("\n  ", nets);
                            c.getSource().sendSuccess(() -> Component.literal(text), false);
                            return nets.size();
                        }))
                .then(Commands.literal("trenchmap").requires(s -> s.hasPermission(2))
                        .executes(c -> {
                            final var player = c.getSource().getPlayerOrException();
                            final var map = com.gonk.atlas.content.TrenchMaps.make(c.getSource().getLevel(),
                                    player.blockPosition(), player.getRandom());
                            if (map.isEmpty()) {
                                c.getSource().sendFailure(Component.literal("No trench within reach of here"));
                                return 0;
                            }
                            player.getInventory().placeItemBackInInventory(map);
                            final int[] n = com.gonk.atlas.content.TrenchMaps.counts(c.getSource().getLevel());
                            c.getSource().sendSuccess(() -> Component.literal("Trench map given; " + n[0]
                                    + " caches waiting, " + n[1] + " laid"), false);
                            return 1;
                        }))
                .then(Commands.literal("ships").requires(s -> s.hasPermission(2))
                        .executes(c -> {
                            final List<String> ships = com.gonk.atlas.effects.ShipSeas.report(c.getSource().getLevel());
                            final String text = ships.isEmpty() ? "No vehicles loaded"
                                    : "Vehicles:\n  " + String.join("\n  ", ships);
                            c.getSource().sendSuccess(() -> Component.literal(text), false);
                            return ships.size();
                        }))
                .then(Commands.literal("column").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(c -> column(c, IntegerArgumentType.getInteger(c, "x"),
                                                IntegerArgumentType.getInteger(c, "z"))))))
                .then(Commands.literal("seafloor").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(1000, 200000))
                                .then(Commands.argument("step", IntegerArgumentType.integer(64, 20000))
                                        .executes(c -> seafloor(c, IntegerArgumentType.getInteger(c, "radius"),
                                                IntegerArgumentType.getInteger(c, "step"))))))
                .then(Commands.literal("selftest").requires(s -> s.hasPermission(2))
                        .executes(c -> {
                            final String text = String.join("\n",
                                    com.gonk.atlas.effects.SelfTest.run(c.getSource().getServer().overworld()));
                            c.getSource().sendSuccess(() -> Component.literal(text), false);
                            return 1;
                        }))
                .then(Commands.literal("stats").requires(s -> s.hasPermission(2))
                        .executes(AtlasCommand::stats))
                .then(Commands.literal("biomes").requires(s -> s.hasPermission(2))
                        .executes(c -> biomes(c, (int) c.getSource().getPosition().x,
                                (int) c.getSource().getPosition().z))
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(c -> biomes(c, IntegerArgumentType.getInteger(c, "x"),
                                                IntegerArgumentType.getInteger(c, "z"))))))
                .then(Commands.literal("survey").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(0, 8))
                                .executes(c -> survey(c, IntegerArgumentType.getInteger(c, "radius"),
                                        BlockPos.containing(c.getSource().getPosition())))
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .executes(c -> survey(c, IntegerArgumentType.getInteger(c, "radius"),
                                                        new BlockPos(IntegerArgumentType.getInteger(c, "x"), 64,
                                                                IntegerArgumentType.getInteger(c, "z")))))))));
    }

    // Farthest reach (#132): your own farthest point, then the ten farthest, then who was first
    // across each frontier line. Only your own point is given as coordinates; the others' flags
    // are on the web map.
    private static int reach(CommandContext<CommandSourceStack> c) {
        final Reach reach = Reach.get(c.getSource().getServer());
        final StringBuilder text = new StringBuilder();
        final var player = c.getSource().getPlayer();
        if (player != null) {
            final Reach.Mark mine = reach.of(player.getUUID());
            text.append(mine == null ? "You have no farthest point yet: it is kept as you travel the overworld."
                    : "Your farthest: " + Reach.blocks(mine.distance()) + " blocks out, at " + mine.x() + ", "
                            + mine.z() + ".");
            text.append('\n');
        }
        final List<Reach.Mark> top = reach.top(Reach.TOP);
        if (top.isEmpty()) {
            text.append("Nobody has a farthest point yet.");
        } else {
            text.append("Farthest reach:");
            int rank = 0;
            for (Reach.Mark m : top) {
                text.append("\n  ").append(++rank).append(". ").append(m.name()).append(" - ")
                        .append(Reach.blocks(m.distance())).append(" blocks");
            }
        }
        reach.firsts().forEach((line, m) -> text.append(String.format(java.util.Locale.ROOT,
                "\nFirst across %,d blocks: %s", line, m.name())));
        if (!com.gonk.atlas.AtlasConfig.REACH.get()) {
            text.append("\n(Farthest reach is switched off on this server: nothing new is kept.)");
        }
        final String said = text.toString();
        c.getSource().sendSuccess(() -> Component.literal(said), false);
        return top.size();
    }

    // Where the generator puts the sea floor (#59), without generating anything: a grid of columns
    // around 0,0, grouped by what the depth cut plans there. Floor Y is the generator's own answer
    // (getBaseHeight), so it shows what new chunks will really look like.
    private static int seafloor(CommandContext<CommandSourceStack> c, int radius, int step) {
        final ServerLevel level = c.getSource().getServer().overworld();
        final var gen = level.getChunkSource().getGenerator();
        final var rs = level.getChunkSource().randomState();
        final String[] names = {"land/shelf", "sea, no cut", "deeps cut", "trench cut"};
        final List<List<Integer>> floors = new ArrayList<>();
        final List<List<Integer>> targets = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            floors.add(new ArrayList<>());
            targets.add(new ArrayList<>());
        }
        final AtlasGeometry g = WorldgenState.geometry();
        String firstTrench = null;
        for (int x = -radius; x <= radius; x += step) {
            for (int z = -radius; z <= radius; z += step) {
                final double target = com.gonk.atlas.world.SeaFloor.at(x, z);
                final int band = g.sea(x, z) == null ? 0 : target >= com.gonk.atlas.world.SeaFloor.OFF ? 1
                        : target > -20 ? 2 : 3;
                floors.get(band).add(gen.getBaseHeight(x, z,
                        net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, level, rs));
                if (band >= 2) {
                    targets.get(band).add((int) Math.round(target));
                }
                if (band == 3 && firstTrench == null) {
                    firstTrench = x + " " + z;
                }
            }
        }
        final StringBuilder b = new StringBuilder("Floor Y by planned cut (sea level " + level.getSeaLevel() + "):");
        for (int i = 0; i < names.length; i++) {
            appendStats(b, names[i] + " floor", floors.get(i));
            appendStats(b, names[i] + " target", targets.get(i));
        }
        if (firstTrench != null) {
            b.append("\n  first trench sample at ").append(firstTrench);
        }
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    // One generated column (#59): the planned floor and what is really there between the floor and
    // sea level. Generates the chunk if it does not exist yet.
    private static int column(CommandContext<CommandSourceStack> c, int x, int z) {
        final ServerLevel level = c.getSource().getServer().overworld();
        final ChunkAccess chunk = level.getChunk(x >> 4, z >> 4);
        final double target = com.gonk.atlas.world.SeaFloor.at(x, z);
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(x, 0, z);
        int floor = level.getMinBuildHeight();
        for (int y = level.getSeaLevel(); y >= level.getMinBuildHeight(); y--) {
            final BlockState st = chunk.getBlockState(p.setY(y));
            if (!st.isAir() && st.getFluidState().isEmpty()) {
                floor = y;
                break;
            }
        }
        int water = 0;
        int air = 0;
        int lava = 0;
        int other = 0;
        for (int y = floor + 1; y < level.getSeaLevel(); y++) {
            final BlockState st = chunk.getBlockState(p.setY(y));
            if (st.isAir()) {
                air++;
            } else if (st.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) {
                water++;
            } else if (st.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
                lava++;
            } else {
                other++;
            }
        }
        final String text = String.format("Column %d %d: planned floor %s, solid floor at Y %d (%s); above it to sea "
                + "level: %d water, %d air, %d lava, %d other", x, z,
                target >= com.gonk.atlas.world.SeaFloor.OFF ? "none" : String.format("%.1f", target), floor,
                BuiltInRegistries.BLOCK.getKey(chunk.getBlockState(p.setY(floor)).getBlock()), water, air, lava, other);
        c.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static void appendStats(StringBuilder b, String name, List<Integer> f) {
        if (f.isEmpty()) {
            return;
        }
        java.util.Collections.sort(f);
        b.append(String.format("%n  %-22s n=%5d  min %4d  p10 %4d  median %4d  p90 %4d  max %4d", name, f.size(),
                f.get(0), f.get(f.size() / 10), f.get(f.size() / 2), f.get(f.size() * 9 / 10), f.get(f.size() - 1)));
    }

    private static int describe(CommandContext<CommandSourceStack> c, int x, int z) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            c.getSource().sendFailure(Component.literal("Atlas is not running on this server"));
            return 0;
        }
        final AtlasGeometry.Sample s = g.sample(x, z);
        final AtlasGeometry.Sea sea = g.sea(x, z, s);
        if (sea != null && WorldgenState.seas() != null) {
            return describeSea(c, g, sea);
        }
        if (s.plate() == null) {
            c.getSource().sendSuccess(() -> Component.literal("Open ocean"), false);
            return 1;
        }
        final RegionInfo info = RegionInfoService.info(c.getSource().getServer(), s.plate(), s.region());
        final StringBuilder b = new StringBuilder();
        b.append(info.name()).append(", ").append(info.continent())
                .append(s.land() ? "" : " (offshore)")
                .append("\n  discovered by: ").append(info.regionFinder().isEmpty() ? "nobody yet" : info.regionFinder())
                .append(" (continent: ").append(info.continentFinder().isEmpty() ? "nobody yet" : info.continentFinder())
                .append(")")
                .append(info.preset().isEmpty() ? "" : "\n  preset: " + info.preset() + " (" + info.tier() + ")")
                .append("\n  stone: ").append(stone(info.stone()))
                .append("\n  ores: ").append(list(info.ores()))
                .append("\n  wild plants: ").append(list(info.plants()))
                .append("\n  trees: ").append(list(info.trees()))
                .append("\n  monsters: ").append(list(info.monsters()))
                .append("\n  animals: ").append(list(info.creatures()));
        if (info.levelMin() >= 0) {
            b.append("\n  enemies: level ").append(info.levelMin()).append("-").append(info.levelMax());
        }
        if (!info.traits().isEmpty()) {
            b.append("\n  traits: ").append(String.join(", ", info.traits()));
        }
        if (!info.hazards().isEmpty()) {
            b.append("\n  hazards: ").append(String.join(", ", info.hazards()));
        }
        if (!info.boons().isEmpty()) {
            b.append("\n  boons: ").append(String.join(", ", info.boons()));
        }
        if (c.getSource().hasPermission(2)) {
            final var rolls = WorldgenState.rolls();
            final var e = rolls.roll(s.plate(), s.region()).effects();
            final var book = rolls.book();
            b.append("\n  rules version ").append(book == null ? 0 : book.indexOf(s.plate()))
                    .append(book != null && book.frozen(s.plate()) ? " (frozen)" : " (current)")
                    .append(String.format("  trees x%.2f plants x%.2f monsterCap x%.2f danger %+d champions x%.2f",
                            e.treeDensity(), e.plantDensity(), e.monsterCap(), e.danger(), e.champions()));
            if (!e.surface().isEmpty()) {
                b.append("\n  surface: ").append(String.join(", ", e.surface())).append(" (depth ")
                        .append(e.surfaceDepth()).append(")");
            }
            if (!e.features().isEmpty()) {
                b.append("\n  features: ").append(String.join(", ", e.features()));
            }
            if (!e.wanderers().isEmpty()) {
                b.append("\n  wanderers: ").append(String.join("; ", e.wanderers()))
                        .append(String.format(" (%.1f/min)", e.wanderRate()));
            }
        }
        // The numbers behind it, for operators checking the generator.
        if (c.getSource().hasPermission(2)) {
            b.append(String.format("\n  plate %d,%d region %d  d=%.2f edge=%.2f", s.plate().i(), s.plate().j(),
                    s.region(), s.d(), s.edge()));
            final var router = c.getSource().getServer().overworld().getChunkSource().randomState().router();
            final var point = new net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext(x, 64, z);
            b.append(String.format("\n  continentalness %.3f  temperature %.3f  humidity %.3f",
                    router.continents().compute(point), router.temperature().compute(point),
                    router.vegetation().compute(point)));
        }
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    // A sea (#58): its name, type, water, finder, enemy levels and effects; the numbers for operators.
    private static int describeSea(CommandContext<CommandSourceStack> c, AtlasGeometry g, AtlasGeometry.Sea sea) {
        final RegionInfo info = RegionInfoService.sea(c.getSource().getServer(), sea);
        final StringBuilder b = new StringBuilder();
        b.append(info.name()).append(" (sea)")
                .append("\n  type: ").append(info.preset()).append(info.tier().isEmpty() ? "" : " (" + info.tier() + ")")
                .append(info.kind().isEmpty() ? "" : "\n  water: " + info.kind())
                .append("\n  discovered by: ").append(info.regionFinder().isEmpty() ? "nobody yet" : info.regionFinder());
        if (info.levelMin() >= 0) {
            b.append("\n  enemies: level ").append(info.levelMin()).append("-").append(info.levelMax());
        }
        if (!info.hazards().isEmpty()) {
            b.append("\n  hazards: ").append(String.join(", ", info.hazards()));
        }
        if (!info.boons().isEmpty()) {
            b.append("\n  boons: ").append(String.join(", ", info.boons()));
        }
        if (!info.monsters().isEmpty() || !info.creatures().isEmpty()) {
            b.append("\n  wanderers: ").append(list(info.monsters())).append(" ").append(list(info.creatures()));
        }
        if (c.getSource().hasPermission(2)) {
            final var seas = WorldgenState.seas();
            final var e = seas.roll(sea).effects();
            final var book = seas.book();
            b.append(String.format("\n  sea cell %d,%d  anchor %d %d  presets version %d%s", sea.i(), sea.j(),
                    (int) g.seaAnchor(sea.i(), sea.j())[0], (int) g.seaAnchor(sea.i(), sea.j())[1],
                    book == null ? 0 : book.indexOf(sea.i(), sea.j()),
                    book != null && book.frozen(sea.i(), sea.j()) ? " (frozen)" : " (current)"))
                    .append(String.format("  monsterCap x%.2f danger %+d champions x%.2f", e.monsterCap(), e.danger(),
                            e.champions()));
            if (!e.wanderers().isEmpty()) {
                b.append("\n  wanderer entries: ").append(String.join("; ", e.wanderers()))
                        .append(String.format(" (%.1f/min)", e.wanderRate()));
            }
        }
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    private static int renameSea(CommandContext<CommandSourceStack> c, String raw) {
        return renameSea(c, raw, false);
    }

    private static int renameSea(CommandContext<CommandSourceStack> c, String raw, boolean ocean) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null || WorldgenState.seas() == null) {
            c.getSource().sendFailure(Component.literal("Atlas is not running on this server"));
            return 0;
        }
        final ColumnPos pos = ColumnPosArgument.getColumnPos(c, "pos");
        final AtlasGeometry.Sea sea = g.sea(pos.x(), pos.z());
        if (sea == null) {
            c.getSource().sendFailure(Component.literal("There is no sea at " + pos.x() + " " + pos.z()
                    + " - that is land or a coast's shelf"));
            return 0;
        }
        final Renames.Result r = Renames.applySea(c.getSource().getServer(), g, sea, raw,
                Renames.By.operator(c.getSource().getTextName()), ocean);
        if (!r.ok()) {
            c.getSource().sendFailure(Component.literal(r.message()));
            return 0;
        }
        c.getSource().sendSuccess(() -> Component.literal(r.message()), true);
        return 1;
    }

    // Every sea within `cells` sea cells of the origin: its name, type, water and anchor point (open
    // water of its own, where its map label sits), then the count of each type.
    // A picture of the seas within `radius` blocks of the origin under sea layout 1 or 2 (#95),
    // written to atlas-seamap-<layout>.png in the server's folder: land grey-green, the coastal
    // shelf sand, each sea region its own colour with dark borders, islands yellow. Layout 2 can be
    // looked at this way on a world that still uses layout 1; nothing in the world changes.
    // The ocean current (#101) at a point: its speed and heading, and where the nearest strong
    // current is within 4,000 blocks if this is not one.
    private static int current(CommandContext<CommandSourceStack> c, int x, int z) {
        final double[] f = com.gonk.atlas.server.CurrentField.now(x, z);
        if (f == null) {
            c.getSource().sendFailure(Component.literal("Atlas is not running on this server"));
            return 0;
        }
        final double top = com.gonk.atlas.server.CurrentField.speed();
        final StringBuilder b = new StringBuilder(String.format("Current at %d %d: %.2f blocks/s toward %.2f %.2f", x, z,
                Math.hypot(f[0], f[1]), f[0], f[1]));
        b.append("\n").append(com.gonk.atlas.server.CurrentField.probe(x, z));
        if (Math.hypot(f[0], f[1]) < 0.9 * top) {
            double best = Double.MAX_VALUE;
            int bx = 0;
            int bz = 0;
            for (int dx = -4000; dx <= 4000; dx += 50) {
                for (int dz = -4000; dz <= 4000; dz += 50) {
                    if ((double) dx * dx + (double) dz * dz >= best) {
                        continue;
                    }
                    final double[] q = com.gonk.atlas.server.CurrentField.now(x + dx, z + dz);
                    if (q != null && Math.hypot(q[0], q[1]) >= 0.9 * top) {
                        best = (double) dx * dx + (double) dz * dz;
                        bx = x + dx;
                        bz = z + dz;
                    }
                }
            }
            b.append(best == Double.MAX_VALUE ? "\nNo strong current within 4000 blocks"
                    : String.format("\nNearest strong current: %d %d", bx, bz));
        }
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    // A picture of the ocean currents (#101) within `radius` blocks of a point, written to
    // atlas-currentmap.png in the server's folder: land green, shelf sand, ice white, still sea
    // dark blue, moving water paler the faster it runs, with a tick every so often pointing the way
    // it flows. The reply counts the places where a current touches something it must keep off.
    private static int currentMap(CommandContext<CommandSourceStack> c, int cx, int cz, int radius) {
        final AtlasGeometry g = WorldgenState.geometry();
        final net.minecraft.server.MinecraftServer server = c.getSource().getServer();
        if (g == null) {
            return 0;
        }
        final int size = 1000;
        final double step = 2.0 * radius / size;
        final double top = com.gonk.atlas.server.CurrentField.speed();
        final java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        int moving = 0;
        int sea = 0;
        int wrong = 0;
        double fastest = 0;
        for (int px = 0; px < size; px++) {
            for (int pz = 0; pz < size; pz++) {
                final double x = cx - radius + (px + 0.5) * step;
                final double z = cz - radius + (pz + 0.5) * step;
                final AtlasGeometry.Sample s = g.sample(x, z);
                final boolean shut = com.gonk.atlas.server.CurrentField.closed(server, g, x, z);
                final double[] f = com.gonk.atlas.server.CurrentField.now(x, z);
                final double v = f == null ? 0 : Math.hypot(f[0], f[1]) / top;
                int rgb = s.land() ? 0x6B8F5A : !AtlasGeometry.atSea(s) ? 0xD8C890 : shut ? 0xF4F8FF : 0x1F3F66;
                if (!shut) {
                    sea++;
                }
                if (v > 0.02) {
                    moving++;
                    fastest = Math.max(fastest, v * top);
                    if (shut && com.gonk.atlas.server.CurrentField.solid(server, g, x, z)) {
                        wrong++;
                        rgb = 0xFF2020;
                    } else if (!shut) {
                        final int up = (int) (v * 190);
                        rgb = ((0x1F + up) << 16) | ((0x3F + up) << 8) | Math.min(255, 0x66 + up);
                    }
                }
                img.setRGB(px, pz, rgb);
            }
        }
        final java.awt.Graphics2D gr = img.createGraphics();
        gr.setColor(new java.awt.Color(0x10, 0x10, 0x10));
        for (int px = 12; px < size; px += 25) {
            for (int pz = 12; pz < size; pz += 25) {
                final double[] f = com.gonk.atlas.server.CurrentField.now(cx - radius + (px + 0.5) * step,
                        cz - radius + (pz + 0.5) * step);
                if (f == null || Math.hypot(f[0], f[1]) < 0.3 * top) {
                    continue;
                }
                final double l = Math.hypot(f[0], f[1]);
                final int ex = px + (int) Math.round(f[0] / l * 9);
                final int ez = pz + (int) Math.round(f[1] / l * 9);
                gr.drawLine(px, pz, ex, ez);
                gr.fillOval(ex - 2, ez - 2, 4, 4);
            }
        }
        gr.dispose();
        final java.io.File file = new java.io.File("atlas-currentmap.png");
        try {
            javax.imageio.ImageIO.write(img, "png", file);
        } catch (java.io.IOException e) {
            c.getSource().sendFailure(Component.literal("Could not write " + file + ": " + e));
            return 0;
        }
        final String text = String.format("Wrote %s\n%.1f%% of open sea is moving, fastest %.2f blocks/s; "
                + "%d places where a current touches land, shelf or ice", file.getAbsolutePath(),
                sea == 0 ? 0 : 100.0 * moving / sea, fastest, wrong);
        c.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    // A picture of the great rivers (#100) within `radius` blocks of a point, written to
    // atlas-rivermap.png in the server's folder: land green, valley sides darker, water blue, sea
    // grey-blue. Drawn from the geometry alone, so it shows every continent's rivers whether or
    // not the continent is one that gets them; the reply says which do, and lists each river.
    private static int riverMap(CommandContext<CommandSourceStack> c, int cx, int cz, int radius) {
        final AtlasGeometry g = WorldgenState.geometry();
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return 0;
        }
        final int size = 1000;
        final double step = 2.0 * radius / size;
        final java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        final java.util.Map<Long, AtlasGeometry.Plate> seen = new java.util.LinkedHashMap<>();
        for (int px = 0; px < size; px++) {
            for (int pz = 0; pz < size; pz++) {
                final double x = cx - radius + (px + 0.5) * step;
                final double z = cz - radius + (pz + 0.5) * step;
                final AtlasGeometry.Sample s = g.sample(x, z);
                int rgb = s.land() ? 0x6B8F5A : 0x5F7F99;
                if (s.plate() != null && s.keep() <= 0) {
                    seen.putIfAbsent(com.gonk.atlas.roll.RuleBook.key(s.plate().i(), s.plate().j()), s.plate());
                    final com.gonk.atlas.geo.Rivers.At at = g.rivers()
                            .network(s.plate(), com.gonk.atlas.world.RiverWater::natural).at(x, z);
                    if (at != null && (at.water() || at.dist() <= step * 0.8)) {
                        // Bluer at sea level, paler the higher the water stands.
                        final int up = (int) Math.max(0, Math.min(150, (at.level() - 63) * 2.5));
                        rgb = at.water() ? ((0x2F + up) << 16) | ((0x6F + up * 9 / 10) << 8) | 0xE0 : 0x2F6FE0;
                    } else if (at != null && s.land() && at.target() < 4000) {
                        rgb = 0x4F6F45;
                    }
                }
                img.setRGB(px, pz, rgb);
            }
        }
        final java.io.File file = new java.io.File("atlas-rivermap.png");
        try {
            javax.imageio.ImageIO.write(img, "png", file);
        } catch (java.io.IOException e) {
            c.getSource().sendFailure(Component.literal("Could not write " + file + ": " + e));
            return 0;
        }
        final StringBuilder b = new StringBuilder("Wrote " + file.getAbsolutePath());
        for (AtlasGeometry.Plate p : seen.values()) {
            final var network = g.rivers().network(p, com.gonk.atlas.world.RiverWater::natural);
            b.append(String.format("\nplate %d,%d centre %d %d size %d x %d: %d rivers, %s", p.i(), p.j(), (int) p.cx(),
                    (int) p.cz(), (int) p.a(), (int) p.b(), network.rivers().size(),
                    rolls.features(p) >= com.gonk.atlas.roll.RuleSet.RIVERS ? "cut here" : "NOT cut (older rules)"));
            for (var r : network.rivers()) {
                b.append(String.format("\n  %s from %d %d to %d %d, %d blocks%s%s",
                        com.gonk.atlas.roll.Names.river(g.seed, p.i(), p.j(), network.rivers().indexOf(r), r.kind())
                                + " (" + r.kind() + ")",
                        (int) r.sx(), (int) r.sz(), (int) r.ex(), (int) r.ez(), (int) r.length(),
                        r.mouths() > 0 ? ", " + r.mouths() + " mouths" : "", r.notes().isEmpty() ? "" : ", " + r.notes()));
            }
            final java.util.List<com.gonk.atlas.geo.Rivers.Fall> falls = new java.util.ArrayList<>(network.falls());
            falls.sort(java.util.Comparator.comparingInt((com.gonk.atlas.geo.Rivers.Fall f) -> f.to() - f.from()));
            b.append("\n  " + g.rivers().kept(p, com.gonk.atlas.world.RiverWater::natural));
            b.append("\n  " + falls.size() + " waterfalls");
            // How the quick reading of the land compares with a real column, at this continent's centre.
            final var lvl = c.getSource().getLevel();
            b.append(String.format(" (ground check at centre: read %d, real %d)",
                    (int) com.gonk.atlas.world.RiverWater.natural(p.cx(), p.cz()),
                    com.gonk.atlas.world.RiverWater.exact(lvl, (int) p.cx(), (int) p.cz())));
            for (int k = 0; k < Math.min(8, falls.size()); k++) {
                final var f = falls.get(k);
                b.append(String.format("; %d high %s at %d %d (%d to %d)", f.from() - f.to(), f.lip(), (int) f.x(),
                        (int) f.z(), f.from(), f.to()));
            }
        }
        final String text = b.toString();
        c.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int seaMap(CommandContext<CommandSourceStack> c, int radius, int layout) {
        final AtlasGeometry live = WorldgenState.geometry();
        if (live == null) {
            return 0;
        }
        final AtlasGeometry g = new AtlasGeometry(live.seed, live.spacing, live.landChance, layout);
        final int size = 1000;
        final double step = 2.0 * radius / size;
        final java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        final java.util.Set<AtlasGeometry.Sea> seen = new java.util.HashSet<>();
        int islandPixels = 0;
        for (int px = 0; px < size; px++) {
            for (int pz = 0; pz < size; pz++) {
                final double x = -radius + (px + 0.5) * step;
                final double z = -radius + (pz + 0.5) * step;
                final AtlasGeometry.Sample s = g.sample(x, z);
                int rgb;
                if (s.land() && AtlasGeometry.isIslands(s.plate())) {
                    rgb = 0xF2D24B;
                    islandPixels++;
                } else if (s.land()) {
                    rgb = 0x6B8F5A;
                } else {
                    final AtlasGeometry.SeaAt at = g.seaAt(x, z, s);
                    if (at == null) {
                        rgb = 0xC9C29A;
                    } else if (at.sea().home()) {
                        rgb = 0x9FC4E8;
                    } else {
                        seen.add(at.sea());
                        final long h = com.gonk.atlas.geo.Hash.of(g.seed, 99, at.sea().i(), at.sea().j());
                        final float hue = 0.48f + 0.2f * (float) com.gonk.atlas.geo.Hash.unit(h);
                        final float sat = 0.35f + 0.4f * (float) com.gonk.atlas.geo.Hash.unit(h * 31 + 7);
                        final float val = 0.55f + 0.35f * (float) com.gonk.atlas.geo.Hash.unit(h * 17 + 3);
                        rgb = java.awt.Color.HSBtoRGB(hue, sat, val) & 0xFFFFFF;
                        if (at.edge() < step * 0.9) {
                            rgb = 0x101820;
                        }
                    }
                }
                img.setRGB(px, pz, rgb);
            }
        }
        final java.io.File file = new java.io.File("atlas-seamap-" + layout + ".png");
        try {
            javax.imageio.ImageIO.write(img, "png", file);
        } catch (java.io.IOException e) {
            c.getSource().sendFailure(Component.literal("Could not write " + file + ": " + e));
            return 0;
        }
        final int seas = seen.size();
        final int isles = islandPixels;
        // The largest few islands in view, to go and look at.
        final java.util.List<AtlasGeometry.Island> big = new java.util.ArrayList<>();
        for (AtlasGeometry.Sea sea : seen) {
            big.addAll(java.util.List.of(g.islands(sea.i(), sea.j())));
        }
        big.sort(java.util.Comparator.comparingDouble(AtlasGeometry.Island::r).reversed());
        final StringBuilder where = new StringBuilder();
        for (int k = 0; k < Math.min(6, big.size()); k++) {
            where.append(String.format(" [%d %d r%d]", (int) big.get(k).x(), (int) big.get(k).z(), (int) big.get(k).r()));
        }
        final String islandsAt = big.size() + " islands, largest:" + where;
        c.getSource().sendSuccess(() -> Component.literal("Wrote " + file.getAbsolutePath() + ": " + seas
                + " sea regions in view, " + isles + " island pixels at " + (int) step + " blocks a pixel; " + islandsAt), false);
        return 1;
    }

    private static int seas(CommandContext<CommandSourceStack> c, int cells) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null || WorldgenState.seas() == null) {
            return 0;
        }
        final StringBuilder b = new StringBuilder();
        final Map<String, Integer> counts = new TreeMap<>();
        for (int i = -cells; i <= cells; i++) {
            for (int j = -cells; j <= cells; j++) {
                final AtlasGeometry.Sea sea = new AtlasGeometry.Sea(i, j);
                final double[] anchor = g.seaAnchor(i, j);
                final int x = (int) anchor[0];
                final int z = (int) anchor[1];
                final AtlasGeometry.Sea at = g.sea(x, z);
                final boolean open = at != null && at.i() == i && at.j() == j;
                final RegionInfo info = RegionInfoService.sea(c.getSource().getServer(), sea);
                counts.merge(info.preset(), 1, Integer::sum);
                b.append(String.format("\n%-22s %-16s %-9s cell %d,%d  %d %d%s", info.name(), info.preset(),
                        info.kind(), i, j, x, z, open ? "" : "  (no open water found)"));
            }
        }
        b.append("\n");
        counts.forEach((k, v) -> b.append("\n  ").append(k).append(": ").append(v));
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    // Renames (or, with name == null, un-renames) the continent or region at the position: the
    // operator override for the discoverer's rename on the map (#18). See Renames.
    private static int rename(CommandContext<CommandSourceStack> c, boolean continent, String raw) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            c.getSource().sendFailure(Component.literal("Atlas is not running on this server"));
            return 0;
        }
        final ColumnPos pos = ColumnPosArgument.getColumnPos(c, "pos");
        final AtlasGeometry.Sample s = g.sample(pos.x(), pos.z());
        if (s.plate() == null) {
            c.getSource().sendFailure(Component.literal("That is open ocean - no continent or region at "
                    + pos.x() + " " + pos.z()));
            return 0;
        }
        final Renames.Result r = Renames.apply(c.getSource().getServer(), g, s.plate(), s.region(), continent, raw,
                Renames.By.operator(c.getSource().getTextName()));
        if (!r.ok()) {
            c.getSource().sendFailure(Component.literal(r.message()));
            return 0;
        }
        c.getSource().sendSuccess(() -> Component.literal(r.message()), true);
        return 1;
    }

    // Every continent within `plates` plates of the origin, with each region's rolls. For
    // checking a world's layout without walking it.
    private static int list(CommandContext<CommandSourceStack> c, int plates) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return 0;
        }
        final StringBuilder b = new StringBuilder();
        for (int i = -plates; i <= plates; i++) {
            for (int j = -plates; j <= plates; j++) {
                final AtlasGeometry.Plate p = g.plate(i, j);
                if (!p.exists()) {
                    continue;
                }
                for (int r = 0; r < p.regionCount(); r++) {
                    final RegionInfo info = RegionInfoService.info(c.getSource().getServer(), p, r);
                    if (r == 0) {
                        b.append(String.format("\n%s (plate %d,%d, centre %d %d, %d x %d blocks)", info.continent(),
                                i, j, (int) p.cx(), (int) p.cz(), (int) (2 * p.a()), (int) (2 * p.b())));
                    }
                    b.append(String.format("\n  %-20s %d %d  stone: %s  ores: %s  plants: %s  trees: %s",
                            info.name(), (int) p.regionX(r), (int) p.regionZ(r), stone(info.stone()),
                            list(info.ores()), list(info.plants()), list(info.trees())));
                }
            }
        }
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    // Every region within `plates` cells of the origin that rolled a preset, with where its seed
    // point is, then how many of each preset turned up. For finding one to walk to.
    private static int presets(CommandContext<CommandSourceStack> c, int plates) {
        final AtlasGeometry g = WorldgenState.geometry();
        final var rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return 0;
        }
        final StringBuilder b = new StringBuilder();
        final Map<String, Integer> counts = new TreeMap<>();
        final Map<String, Integer> traits = new TreeMap<>();
        final java.util.List<String> intruders = new java.util.ArrayList<>();
        int regions = 0;
        // Per frontier tier (#99): regions, presets, rare-or-better presets, traits, ores, abundant ores.
        final Map<String, int[]> tiers = new java.util.LinkedHashMap<>();
        tiers.put("(none)", new int[6]);
        rolls.presets().frontierTiers().forEach(t -> tiers.put(t.name(), new int[6]));
        for (int i = -plates; i <= plates; i++) {
            for (int j = -plates; j <= plates; j++) {
                final AtlasGeometry.Plate p = g.plate(i, j);
                if (!p.exists()) {
                    continue;
                }
                for (int r = 0; r < p.regionCount(); r++) {
                    regions++;
                    final var preset = rolls.presets().at(p, r);
                    final var roll = rolls.roll(p, r);
                    roll.traits().forEach(t -> traits.merge(t, 1, Integer::sum));
                    final String tierName = rolls.presets().frontier(p).name();
                    final int[] n = tiers.computeIfAbsent(tierName.isEmpty() ? "(none)" : tierName, k -> new int[6]);
                    n[0]++;
                    n[1] += preset == null ? 0 : 1;
                    n[2] += preset != null && (preset.tier().equals("rare") || preset.tier().equals("legendary")) ? 1 : 0;
                    n[3] += roll.traits().size();
                    n[4] += roll.ores().size();
                    n[5] += (int) roll.ores().stream().filter(o -> o.abundant()).count();
                    if (preset == null && !roll.effects().wanderers().isEmpty()) {
                        intruders.add(roll.effects().wanderers().get(0).split(",")[0] + " at plate " + p.i() + ","
                                + p.j() + " region " + r);
                    }
                    if (preset == null) {
                        continue;
                    }
                    counts.merge(preset.id(), 1, Integer::sum);
                    b.append(String.format("\n  %-18s %-10s plate %d,%d region %d at %d %d", preset.id(),
                            preset.tier(), i, j, r, (int) p.regionX(r), (int) p.regionZ(r)));
                }
            }
        }
        final String text = counts.values().stream().mapToInt(Integer::intValue).sum() + " of " + regions
                + " regions rolled a preset (" + rolls.presets().all().size() + " presets loaded): " + counts + b
                + "\ntraits: " + traits + "\nintruders: " + intruders + "\nfrontier: " + tiers.entrySet().stream()
                        .map(e -> String.format("%s regions=%d presets=%d rare+=%d traits=%d ores=%d abundant=%d",
                                e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2], e.getValue()[3],
                                e.getValue()[4], e.getValue()[5]))
                        .collect(java.util.stream.Collectors.joining("; "));
        c.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    // Blocks the plant pool's features place: Farmer's Delight's wild_* crops, flax, fluffy, and
    // the vanilla patches. A heuristic for the survey only.
    private static boolean wildPlant(String path) {
        return path.startsWith("wild_") || path.equals("pumpkin") || path.equals("melon")
                || path.equals("sweet_berry_bush") || path.equals("bamboo") || path.contains("flax")
                || path.contains("fluffy") || path.contains("pepper");
    }

    private static java.util.Set<net.minecraft.resources.ResourceLocation> allowedTrunks(BlockPos at) {
        final java.util.Set<net.minecraft.resources.ResourceLocation> out = new java.util.HashSet<>();
        final AtlasGeometry g = WorldgenState.geometry();
        final var rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return out;
        }
        rolls.universalTrees().forEach(t -> out.addAll(t.trunks()));
        final AtlasGeometry.Sample s = g.sample(at.getX(), at.getZ());
        if (s.plate() != null) {
            rolls.roll(s.plate(), s.region()).trees().forEach(t -> out.addAll(t.trunks()));
        }
        return out;
    }

    private static java.util.Set<net.minecraft.resources.ResourceLocation> managedTrunks() {
        final java.util.Set<net.minecraft.resources.ResourceLocation> out = new java.util.HashSet<>();
        final var rolls = WorldgenState.rolls();
        if (rolls != null) {
            rolls.trees().forEach(t -> out.addAll(t.trunks()));
        }
        return out;
    }

    private static String stone(String id) {
        if (id.isEmpty()) {
            return "stone";
        }
        return id.startsWith("minecraft:") ? id.substring(10) : id;
    }

    private static String list(java.util.List<RegionInfo.Entry> entries) {
        if (entries.isEmpty()) {
            return "none";
        }
        final StringBuilder b = new StringBuilder();
        for (RegionInfo.Entry e : entries) {
            if (b.length() > 0) {
                b.append(", ");
            }
            final String id = e.id().startsWith("minecraft:") ? e.id().substring(10) : e.id();
            b.append(id).append(e.abundant() ? " (ABUNDANT)" : "");
        }
        return b.toString();
    }

    private static int stats(CommandContext<CommandSourceStack> c) {
        final StringBuilder b = new StringBuilder("Plant and tree gate decisions since start:");
        com.gonk.atlas.world.RegionStats.snapshot().forEach((k, v) -> b.append(String.format("%n  %8d  %s", v, k)));
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    private static int biomes(CommandContext<CommandSourceStack> c, int x, int z) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return 0;
        }
        final AtlasGeometry.Sample s = g.sample(x, z);
        if (s.plate() == null) {
            c.getSource().sendFailure(Component.literal("Open ocean"));
            return 0;
        }
        final ServerLevel overworld = c.getSource().getServer().overworld();
        final RegionInfo info = RegionInfoService.info(c.getSource().getServer(), s.plate(), s.region());
        final Map<String, Integer> mix = RegionInfoService.biomeMix(overworld, g, s.plate(), s.region());
        final int total = mix.values().stream().mapToInt(Integer::intValue).sum();
        final StringBuilder b = new StringBuilder(info.name()).append(": ").append(mix.size())
                .append(" biomes over ").append(total).append(" land points");
        if (ModList.get().isLoaded("terrablender")) {
            final String table = TerraBlenderLayout.tableName(s.plate(), s.region());
            b.append("\n  TerraBlender layout: ").append(table == null ? "mixed (lock off)" : table);
        }
        mix.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> b.append(String.format("\n  %5.1f%%  %s", 100.0 * e.getValue() / Math.max(1, total),
                        e.getKey())));
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }

    private static int survey(CommandContext<CommandSourceStack> c, int radius, BlockPos at) {
        final ServerLevel level = c.getSource().getLevel() != null ? c.getSource().getLevel()
                : c.getSource().getServer().overworld();
        final int cx0 = at.getX() >> 4;
        final int cz0 = at.getZ() >> 4;
        final Map<String, Integer> counts = new TreeMap<>();
        final Map<String, Integer> biomes = new TreeMap<>();
        final Map<String, Integer> stones = new TreeMap<>();
        final Map<String, Integer> logs = new TreeMap<>();
        // A log of a tree type the region did not roll, with where the first one was found: the
        // tree gate should leave none, so any here is a structure, a missed feature, or a bug.
        final Map<String, BlockPos> stray = new TreeMap<>();
        final java.util.Set<net.minecraft.resources.ResourceLocation> allowed = allowedTrunks(at);
        final java.util.Set<net.minecraft.resources.ResourceLocation> managed = managedTrunks();
        final Map<String, Integer> plants = new TreeMap<>();
        final Map<String, Integer> ground = new TreeMap<>();
        int chunks = 0;
        for (int cx = cx0 - radius; cx <= cx0 + radius; cx++) {
            for (int cz = cz0 - radius; cz <= cz0 + radius; cz++) {
                final ChunkAccess chunk = level.getChunk(cx, cz);
                chunks++;
                level.getBiome(new BlockPos((cx << 4) + 8, 70, (cz << 4) + 8)).unwrapKey()
                        .ifPresent(k -> biomes.merge(k.location().getPath(), 1, Integer::sum));
                final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
                // The ground: the highest block under any leaves and plants, per column (#41 surfaces).
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        final int top = chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types
                                .MOTION_BLOCKING_NO_LEAVES, dx, dz) - 1;
                        final BlockState g = chunk.getBlockState(p.set((cx << 4) + dx, top, (cz << 4) + dz));
                        if (g.getFluidState().isEmpty()) {
                            ground.merge(BuiltInRegistries.BLOCK.getKey(g.getBlock()).getPath(), 1, Integer::sum);
                        }
                    }
                }
                for (int y = level.getMinBuildHeight(); y < level.getMaxBuildHeight(); y++) {
                    for (int dx = 0; dx < 16; dx++) {
                        for (int dz = 0; dz < 16; dz++) {
                            p.set((cx << 4) + dx, y, (cz << 4) + dz);
                            final BlockState st = chunk.getBlockState(p);
                            final String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
                            if (id.endsWith("_ore") || id.startsWith("ore_")) {
                                counts.merge(id.replace("deepslate_", ""), 1, Integer::sum);
                            } else if (st.is(net.minecraft.tags.BlockTags.LOGS)) {
                                final var key = BuiltInRegistries.BLOCK.getKey(st.getBlock());
                                logs.merge(key.toString(), 1, Integer::sum);
                                if (managed.contains(key) && !allowed.contains(key)) {
                                    stray.putIfAbsent(key.toString(), p.immutable());
                                }
                            } else if (wildPlant(id)) {
                                plants.merge(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString(), 1,
                                        Integer::sum);
                            } else if (st.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)) {
                                stones.merge(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString(), 1,
                                        Integer::sum);
                            }
                        }
                    }
                }
            }
        }
        final int n = chunks;
        final StringBuilder b = new StringBuilder("Ore blocks in " + n + " chunks:");
        counts.forEach((k, v) -> b.append(String.format("\n  %-22s %6d  (%.1f/chunk)", k, v, v / (double) n)));
        b.append("\nStone blocks: ").append(stones);
        b.append("\nLog blocks: ").append(logs);
        b.append("\nWild plant blocks: ").append(plants);
        if (!stray.isEmpty()) {
            b.append("\nLogs of tree types this region did not roll (first found at): ").append(stray);
        }
        b.append("\nGround (top block per land column): ").append(ground);
        b.append("\nBiomes (chunk centres): ").append(biomes);
        final BlockPos mid = new BlockPos(at.getX(),
                level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, at.getX(), at.getZ()),
                at.getZ());
        final var biome = level.getBiome(mid);
        for (MobCategory cat : new MobCategory[] {MobCategory.MONSTER, MobCategory.CREATURE}) {
            final var base = level.getChunkSource().getGenerator().getMobsAt(biome, level.structureManager(), cat, mid);
            final var list = net.neoforged.neoforge.event.EventHooks.getPotentialSpawns(level, cat, mid, base);
            b.append("\n").append(cat.getName()).append(" spawns at centre: ");
            list.unwrap().forEach(d -> b.append(BuiltInRegistries.ENTITY_TYPE.getKey(d.type).getPath())
                    .append("(").append(d.getWeight().asInt()).append(") "));
        }
        c.getSource().sendSuccess(() -> Component.literal(b.toString()), false);
        return 1;
    }
}
