package com.thee.the_e.stock;

import java.util.Locale;
import java.util.Map;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// /station — read and set what a colony can trade.
//
// THIS IS THE ONLY WAY TO SEE THE STATION LEDGER, which is why it exists at all rather than
// waiting for a GUI. The ledger is global SavedData keyed by colony: there is no block to
// right-click that holds it and no screen that shows it yet, so without this command a
// correctly-working station is indistinguishable from a broken one.
//
// NO MINECOLONIES TYPES, deliberately, even though every ledger here was created by a
// Minecolonies building. A colony is named by an int and a dimension, and the binding from
// settlement to colony was recorded by StationService while the chunks were loaded, so this
// command reads and writes a colony's trade stock with nothing loaded and no guard.
//
// Quotas are the one WRITE here, and they are the knob the top-up pass reads: "keep this many
// of this item in the station" is the whole instruction a player gives the Courier network.
// Deliberately operator-level for now — per-player quota setting belongs on the station's GUI
// with the colony's own permission ranks behind it, not on a command.
public final class StationCommand {

    private StationCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        // The build context comes off the event, same as SettlementCommand. ItemArgument
        // needs one to resolve item ids against the server's registries, and constructing a
        // stand-in would give the command a different item set from the rest of the mod.
        register(event.getDispatcher(), event.getBuildContext());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher,
            CommandBuildContext buildContext) {
        dispatcher.register(Commands.literal("station")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("list").executes(StationCommand::list))
                // Rail freight (thee 1.42.0): every colony's platforms, every consignment waiting
                // for a train and every waybill aboard one. The only window onto freight besides
                // the station screen, and the first thing to run when goods "never left".
                .then(Commands.literal("freight").executes(StationCommand::freight))
                // Could a colony boat sail between two points? (#79; freight/SurveyProbe.)
                .then(Commands.literal("survey")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    com.thee.the_e.freight.SurveyProbe.describe()), false);
                            return 1;
                        })
                        .then(Commands.argument("x1", IntegerArgumentType.integer())
                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                        .then(Commands.argument("z2", IntegerArgumentType.integer())
                                .executes(ctx -> survey(ctx, 24))
                                .then(Commands.argument("reach", IntegerArgumentType.integer(1, 512))
                                        .executes(ctx -> survey(ctx, IntegerArgumentType.getInteger(ctx, "reach")))))))))
                .then(Commands.literal("quota")
                        .then(Commands.argument("settlement", StringArgumentType.string())
                                .then(Commands.argument("item", ItemArgument.item(buildContext))
                                        .then(Commands.argument("target", IntegerArgumentType.integer(0, 1 << 20))
                                                .executes(StationCommand::quota))))));
    }

    private static int survey(CommandContext<CommandSourceStack> ctx, int reach) {
        final net.minecraft.core.BlockPos a = new net.minecraft.core.BlockPos(
                IntegerArgumentType.getInteger(ctx, "x1"), 0, IntegerArgumentType.getInteger(ctx, "z1"));
        final net.minecraft.core.BlockPos b = new net.minecraft.core.BlockPos(
                IntegerArgumentType.getInteger(ctx, "x2"), 0, IntegerArgumentType.getInteger(ctx, "z2"));
        com.thee.the_e.freight.SurveyProbe.start(ctx.getSource().getServer().overworld(), a, b, reach);
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Survey started; /station survey reports on it."), false);
        return 1;
    }

    private static int freight(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final net.minecraft.server.MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        if (!com.thee.the_e.freight.FreightService.enabled()) {
            source.sendFailure(Component.literal(
                    "Freight is off (freight.enabled, or neither Create nor Sable is present)."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Platforms:"), false);
        for (com.thee.the_e.settlement.Settlement settlement : data.all()) {
            final java.util.List<String> platforms =
                    com.thee.the_e.freight.FreightService.describePlatforms(server, data, settlement);
            if (!platforms.isEmpty()) {
                source.sendSuccess(() -> Component.literal(" " + settlement.name() + ": "
                        + String.join("; ", platforms)), false);
            }
        }
        final com.thee.the_e.freight.FreightData freight = com.thee.the_e.freight.FreightData.get(server);
        final long now = server.overworld().getGameTime();
        // Docks and the surveyed water routes between them (#9, thee 1.47.0).
        if (com.thee.the_e.freight.Vessels.waterEnabled()) {
            source.sendSuccess(() -> Component.literal("Water routes:"), false);
            for (String line : com.thee.the_e.freight.WaterRoutes.describe(server, data)) {
                source.sendSuccess(() -> Component.literal(" " + line), false);
            }
        }
        // Ships and the colonies each has docked at lately (what "served" reads).
        if (com.thee.the_e.freight.Vessels.enabled()) {
            final java.util.List<String> vessels = com.thee.the_e.freight.Vessels.describe(server, data);
            source.sendSuccess(() -> Component.literal(vessels.size() + " ship(s) seen at a dock:"), false);
            for (String line : vessels) {
                source.sendSuccess(() -> Component.literal(" " + line), false);
            }
        }
        source.sendSuccess(() -> Component.literal(freight.waiting().size() + " consignment(s) waiting for a carrier:"), false);
        for (com.thee.the_e.freight.Consignment c : freight.waiting()) {
            final var from = data.byId(c.originId());
            final var to = data.byId(c.destinationId());
            source.sendSuccess(() -> Component.literal(String.format(java.util.Locale.ROOT,
                    " %s -> %s: %d x %s, waiting %.1f day(s)",
                    from == null ? "<gone>" : from.name(), to == null ? "<gone>" : to.name(), c.amount(),
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(c.item()).getPath(),
                    (now - c.createdTick()) / 24000.0D)), false);
        }
        source.sendSuccess(() -> Component.literal(freight.aboard().size() + " waybill(s) aboard trains and vessels:"), false);
        for (com.thee.the_e.freight.Waybill w : freight.aboard()) {
            final var from = data.byId(w.originId());
            final var to = data.byId(w.destinationId());
            source.sendSuccess(() -> Component.literal(String.format(java.util.Locale.ROOT,
                    " %s (%s): %s -> %s, %d x %s",
                    w.trainName().isBlank() ? "<unnamed>" : w.trainName(), w.carrier(),
                    from == null ? "<gone>" : from.name(), to == null ? "<gone>" : to.name(), w.count(),
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(w.item()).getPath())), false);
        }
        return freight.waiting().size() + freight.aboard().size();
    }

    // Every ledger this world knows about: its colony, its frontages, what it holds and what
    // it is asking for. One line per ledger plus the goods, because the alternative at this
    // cardinality (a handful of colonies) is a paging UI nobody needs.
    private static int list(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        if (data.stationLedgers().isEmpty()) {
            source.sendSuccess(() -> Component.literal(
                    "No caravan stations. Place a Caravan Station hut in a colony and let the "
                            + "Builder finish it."), false);
            return 0;
        }
        for (StationLedger ledger : data.stationLedgers()) {
            // Capacity is a settlement property, so it comes from the STORE rather than the
            // ledger: tier capacity plus a bonus per station hut. An unbound ledger reports
            // only the station bonus, which is the honest figure for a colony nobody has
            // chartered a settlement on.
            final SettlementStock store = data.stockOf(ledger);
            final String settlement = ledger.settlementId()
                    .map(id -> {
                        Settlement bound = data.byId(id);
                        return bound == null ? "<settlement gone>" : bound.name();
                    })
                    .orElse("<no settlement bound>");
            final StringBuilder frontages = new StringBuilder();
            for (BlockPos pos : ledger.stations()) {
                if (frontages.length() > 0) {
                    frontages.append(", ");
                }
                frontages.append(pos.toShortString());
            }
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "colony %d in %s -> %s | %d/%d items | %d station(s)%s",
                    ledger.colonyId(), ledger.dimension().location(), settlement,
                    store.totalStored(), store.capacity(), ledger.stations().size(),
                    frontages.length() == 0 ? "" : " at " + frontages)), false);
            if (!ledger.goods().isEmpty()) {
                source.sendSuccess(() -> Component.literal("  holds: " + describe(ledger.goods())), false);
            }
            if (!ledger.quotas().isEmpty()) {
                source.sendSuccess(() -> Component.literal("  quota: " + describe(ledger.quotas())), false);
            }
        }
        return data.stationLedgers().size();
    }

    // Addressed by SETTLEMENT rather than by colony id, because a settlement has a name a
    // player already knows and a colony id is a number nothing shows them. The binding is on
    // the ledger, recorded when the station registered.
    private static int quota(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final String name = StringArgumentType.getString(ctx, "settlement");
        final SettlementData data = SettlementData.get(source.getServer());

        final Settlement settlement = data.byName(name);
        if (settlement == null) {
            source.sendFailure(Component.literal("No settlement called \"" + name + "\""));
            return 0;
        }
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            source.sendFailure(Component.literal(settlement.name()
                    + " has no caravan station. Its colony needs one before it can trade."));
            return 0;
        }

        final Item item = ItemArgument.getItem(ctx, "item").getItem();
        final int target = IntegerArgumentType.getInteger(ctx, "target");
        ledger.setQuota(item, target);

        source.sendSuccess(() -> Component.literal(target == 0
                ? settlement.name() + " will stop stocking " + BuiltInRegistries.ITEM.getKey(item)
                : settlement.name() + " will keep " + target + " x "
                        + BuiltInRegistries.ITEM.getKey(item)
                        + " in its station (Couriers deliver from the Warehouse)"), true);
        return target;
    }

    private static String describe(Map<Item, Integer> items) {
        final StringBuilder text = new StringBuilder();
        for (Map.Entry<Item, Integer> entry : items.entrySet()) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(entry.getValue()).append(" x ")
                    .append(BuiltInRegistries.ITEM.getKey(entry.getKey()).getPath());
        }
        return text.toString();
    }
}
