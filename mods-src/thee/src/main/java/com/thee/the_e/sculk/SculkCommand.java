package com.thee.the_e.sculk;

import java.util.Locale;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.theE;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// `/sculk` — reading the Sculk, and forcing it for testing.
//
// READING IS OPEN TO EVERYONE. The Sculk is the thing the whole server is organised against,
// and SCULK.md is blunt about why visibility is not decoration: *"This server is organised
// around its map; a sculk you cannot see is a sculk nobody fights."* The web map is the real
// answer, but a player standing in a field needs to be able to ask what is doing it to them.
//
// WRITING IS OPERATOR-ONLY and exists because the Sculk is otherwise almost impossible to
// test. A node has to be discovered by loading an Ancient City's chunk, then fed for in-game
// weeks to reach a stage worth looking at. `seed` and `feed` collapse that into one command.
public final class SculkCommand {

    private SculkCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("sculk")
                .then(Commands.literal("list").executes(SculkCommand::list))
                .then(Commands.literal("here").executes(SculkCommand::here))
                // Which roads, railways and sea lanes the Sculk has cut, and which city did it.
                .then(Commands.literal("routes").executes(SculkCommand::routes))
                .then(Commands.literal("catalysts")
                        .requires(source -> source.hasPermission(2))
                        .executes(SculkCommand::catalysts))
                .then(Commands.literal("pressure").executes(SculkCommand::pressure))
                // Debug: make a node where you are standing, at a chosen mass. NOT an Ancient
                // City, which is a lie about the world — hence operator-only and never
                // reachable in play. See SculkData.force.
                .then(Commands.literal("seed")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.argument("mass", LongArgumentType.longArg(0))
                                .executes(SculkCommand::seed)))
                // Debug: add mass to the node nearest you, to cross a stage boundary without
                // waiting for in-game weeks of growth.
                .then(Commands.literal("feed")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.argument("mass", LongArgumentType.longArg(1))
                                .executes(SculkCommand::feed)))
                // Debug: fire an invasion now, ignoring the cycle and the cooldown. Without
                // this an invasion needs an empire, a bordering stage-2 node and an in-game
                // day of waiting before anyone can see whether the spawn code works at all.
                .then(Commands.literal("invade")
                        .requires(source -> source.hasPermission(2))
                        .executes(SculkCommand::invade))
                .then(Commands.literal("remove")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(SculkCommand::remove))));
    }

    // ---- reading ---------------------------------------------------------------------

    private static int list(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final SculkData data = SculkData.get(source.getServer());
        if (data.all().isEmpty()) {
            source.sendSuccess(() -> Component.literal(
                    "No sculk nodes recorded. Nodes are discovered when an Ancient City's "
                            + "chunk loads, so none are known until somebody has been near one."), false);
            return 0;
        }
        for (SculkNode node : data.all()) {
            final int stage = SculkService.stage(node);
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "%s - stage %d%s, mass %d, reach %d chunk(s), ceiling %d",
                    node.describe(), stage, node.dormant() ? " DORMANT" : "",
                    node.mass(), SculkService.radiusChunks(node),
                    SculkService.ceilingFor(node))), false);
        }
        return data.all().size();
    }

    private static int routes(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final java.util.List<SculkRoutes.Cut> cuts = SculkRoutes.cuts(source.getServer(),
                com.thee.the_e.settlement.SettlementData.get(source.getServer()));
        if (cuts.isEmpty()) {
            source.sendSuccess(() -> Component.literal(SculkSwitch.enabled()
                    ? "The Sculk has cut nothing." : "The Sculk is switched off; nothing is cut."), false);
            return 0;
        }
        for (SculkRoutes.Cut cut : cuts) {
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "%s between %s and %s: cut by the city at %d, %d (stage %d)",
                    cut.mode() == 1 ? "Railway" : cut.mode() == 2 ? "Sea lane" : "Road", cut.a().name(),
                    cut.b().name(), cut.city().pos().getX(), cut.city().pos().getZ(),
                    SculkService.stage(cut.city()))), false);
        }
        return cuts.size();
    }

    // What is sculking the ground under your feet, and what it would pay to end it.
    private static int here(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final ChunkPos chunk = player.chunkPosition();
        final SculkData data = SculkData.get(source.getServer());
        final SculkNode node = data.strongestAt(player.level().dimension(), chunk);
        if (node == null) {
            source.sendSuccess(() -> Component.literal("This ground is clean."), false);
            return 0;
        }
        final int stage = SculkService.stageAt(node, chunk);
        final var config = com.thee.the_e.market.MarketData.config().sculk();
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "Stage %d, from %s", stage, node.describe())), false);
        source.sendSuccess(() -> Component.literal(stage >= 2
                ? "  no colony may claim this chunk while the stage is 2 or higher"
                : "  claimable - the sculk here is not deep enough to stop a colony"), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "  destroying its heart would pay %s spurs, split by who did the work",
                DebugLog.spurs(config.killBountyFor(Math.max(1, SculkService.stage(node)))))), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "  each strike on the heart takes %d mass and pays %s spurs",
                config.massPerStrike(),
                DebugLog.spurs(Math.round(config.massPerStrike() * config.bountyPerMass())))), false);
        return stage;
    }

    // ---- forcing ---------------------------------------------------------------------

    private static int seed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final long mass = LongArgumentType.getLong(ctx, "mass");
        final SculkData data = SculkData.get(source.getServer());
        final BlockPos pos = player.blockPosition();
        final SculkNode node = data.force(player.level().dimension(), pos, mass,
                source.getServer().overworld().getGameTime());
        // Placed straight away, because the chunk is loaded by definition — the player is
        // standing in it. In play this happens on chunk load instead.
        player.level().setBlockAndUpdate(pos, SculkBlocks.SCULK_HEART.get().defaultBlockState());
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "Seeded %s at stage %d - heart placed at your feet",
                node.describe(), SculkService.stage(node))), true);
        theE.LOGGER.info("[{}] sculk: {} seeded by command at mass {}", theE.MODID,
                node.describe(), mass);
        return 1;
    }

    private static int feed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final long mass = LongArgumentType.getLong(ctx, "mass");
        final SculkData data = SculkData.get(source.getServer());
        final SculkNode node = nearest(data, player);
        if (node == null) {
            source.sendFailure(Component.literal("No sculk node in this dimension"));
            return 0;
        }
        SculkService.feed(source.getServer(), node, mass);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s fed %d mass - now stage %d, mass %d",
                node.describe(), mass, SculkService.stage(node), node.mass())), true);
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
        final SculkData data = SculkData.get(source.getServer());
        if (!data.remove(source.getLevel().dimension(), pos)) {
            source.sendFailure(Component.literal("No node at " + pos.toShortString()));
            return 0;
        }
        if (source.getLevel().getBlockState(pos).is(SculkBlocks.SCULK_HEART.get())) {
            source.getLevel().removeBlock(pos, false);
        }
        source.sendSuccess(() -> Component.literal("Node at " + pos.toShortString()
                + " deleted outright (not the same as destroying its heart - no bounty paid, "
                + "and it cannot be re-seeded because there is nothing left to re-seed)"), true);
        return 1;
    }

    private static int invade(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final int sent = SculkInvasion.forceNow(source.getServer());
        if (sent == 0) {
            source.sendFailure(Component.literal(
                    "Nothing to invade. An invasion needs a colony whose border touches a live "
                            + "node of stage 2 or higher, and a player near it. /sculk list shows "
                            + "the nodes and their stages."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(sent + " invasion(s) sent"), true);
        return sent;
    }

    // Nearest node in the player's dimension, by chunk distance. Only used by debug commands,
    // so a linear scan over tens of nodes is the right implementation.
    private static SculkNode nearest(SculkData data, ServerPlayer player) {
        SculkNode best = null;
        long bestDistance = Long.MAX_VALUE;
        final ChunkPos from = player.chunkPosition();
        for (SculkNode node : data.in(player.level().dimension())) {
            final ChunkPos at = new ChunkPos(node.pos());
            final long dx = at.x - from.x;
            final long dz = at.z - from.z;
            final long distance = dx * dx + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = node;
            }
        }
        return best;
    }

    // Plants every catalyst the chunks around you are owed, and says how many.
    //
    // Spreading is deliberately lazy - catalysts appear as chunks load, or on a
    // once-a-minute sweep around players - which is right for play and useless to
    // anyone trying to see whether it works at all. This makes it immediate and
    // countable, which is also the only way to exercise it on a headless server.
    private static int catalysts(CommandContext<CommandSourceStack> context)
            throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        // getLevel() is NULL on a dedicated-server console - the source has no
        // dimension of its own - so fall back to the overworld rather than throwing.
        // Found by running this command headless, which is the only place it happens.
        net.minecraft.server.level.ServerLevel level = source.getLevel();
        if (level == null) {
            level = source.getServer().overworld();
        }
        final net.minecraft.server.level.ServerLevel target = level;
        final ChunkPos centre = new ChunkPos(BlockPos.containing(source.getPosition()));
        final int planted = SculkTerrain.plantNow(target, centre, 8);
        if (planted == 0) {
            source.sendSuccess(() -> Component.literal(
                    "No catalysts planted. Either nothing here is sculk-held, or every"
                            + " eligible site already has one."), false);
        } else {
            source.sendSuccess(() -> Component.literal(
                    "Planted " + planted + " catalyst(s) within 8 chunks."), false);
        }
        return planted;
    }

    // What the sculk feels at every node, and why.
    //
    // Pressure drives growth and invasions and is completely invisible otherwise, which
    // makes it impossible to balance by playing. Each line explains its own number -
    // which settlement, how far, how big its empire - so a wrong value can be traced to
    // the input that caused it rather than guessed at.
    private static int pressure(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        final var data = SculkData.get(source.getServer());
        if (data.all().isEmpty()) {
            source.sendSuccess(() -> Component.literal("No sculk nodes."), false);
            return 0;
        }
        // THE PURSE IS SHOWN NEXT TO THE PRESSURE THAT FILLS IT, because the two only
        // mean anything together: pressure is a rate, stamina is what that rate has
        // actually bought so far, and "can this city afford a wave" is the question
        // anyone running this command is really asking. The price is printed beside the
        // balance so the answer needs no arithmetic.
        final var purse = com.thee.the_e.market.MarketData.config().sculkStamina();
        for (SculkNode node : data.all()) {
            final var reading = SculkPressure.at(source.getServer(), node);
            final long income = SculkService.incomePerCycleFor(source.getServer(), node);
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "%s  stage %d  pressure %.2f  growth x%.2f%n    stamina %d/%d  +%d per cycle  invasion costs %d%s%n    %s",
                    node.describe(), SculkService.stage(node), reading.pressure(),
                    reading.growthMultiplier(),
                    node.stamina(), purse.cap(), income, purse.invasionCost(),
                    node.stamina() >= purse.invasionCost() ? "  <- CAN AFFORD ONE" : "",
                    reading.why())), false);
        }
        return data.all().size();
    }
}
