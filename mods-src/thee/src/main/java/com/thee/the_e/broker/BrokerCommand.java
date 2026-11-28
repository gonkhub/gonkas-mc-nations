package com.thee.the_e.broker;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import com.thee.the_e.market.CoinPurse;
import com.thee.the_e.market.MarketAccess;
import com.thee.the_e.settlement.Settlement;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// Operator surface for the Mechanical Broker.
//
// `run` exists for exactly the reason `/settlement posts run` does, and the reason is in that
// command's own comment: without it, "the scan ran and declined to trade" and "the scan never
// ran" are indistinguishable, and this project has already been burned by that class of test.
// Five minutes is a long time to wait to learn nothing.
//
// The setters exist because a Broker is otherwise only configurable through a client: the
// filter is a Create value box and the mode and target are buttons on a screen. Nothing here
// can be reached without permission level 2, and none of it does anything a player standing at
// the block could not — these write settings, they do not conjure goods, coin or trades.
//
// Registered as its own top-level command rather than under `/settlement`, following
// NumismaticsIntegration's `/vendor`, `/market` and `/coins`: this addresses a block, not a
// settlement, and `/settlement` is already 1300 lines deep.
public final class BrokerCommand {
    private BrokerCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("broker")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .executes(BrokerCommand::info)
                        .then(Commands.literal("info").executes(BrokerCommand::info))
                        .then(Commands.literal("run").executes(BrokerCommand::run))
                        .then(Commands.literal("mode")
                                .then(Commands.literal("sell")
                                        .executes(context -> setMode(context, BrokerMode.SELL)))
                                .then(Commands.literal("buy")
                                        .executes(context -> setMode(context, BrokerMode.BUY))))
                        .then(Commands.literal("target")
                                .then(Commands.argument("amount", IntegerArgumentType.integer(1))
                                        .executes(BrokerCommand::setTarget)))
                        .then(Commands.literal("filter")
                                .then(Commands.literal("clear").executes(context -> setFilter(context, null)))
                                .then(Commands.argument("item", ItemArgument.item(event.getBuildContext()))
                                        .executes(context -> setFilter(context,
                                                ItemArgument.getItem(context, "item").createItemStack(1, false)))))));
    }

    private static MechanicalBrokerBlockEntity brokerAt(CommandSourceStack source, BlockPos pos) {
        return source.getLevel().getBlockEntity(pos) instanceof MechanicalBrokerBlockEntity broker
                ? broker : null;
    }

    private static int info(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        MechanicalBrokerBlockEntity broker = brokerAt(source, pos);
        if (broker == null) {
            source.sendFailure(Component.literal("No Mechanical Broker at " + pos.toShortString()));
            return 0;
        }

        Settlement serving = MarketAccess
                .nearestTo(source.getServer(), source.getLevel().dimension(), pos)
                .orElse(null);
        Item good = broker.filteredItem() != Items.AIR ? broker.filteredItem() : broker.vault().storedGood();
        long card = broker.cardFunds();

        source.sendSuccess(() -> Component.literal("Mechanical Broker at " + pos.toShortString()), false);
        source.sendSuccess(() -> Component.literal("  serving: "
                + (serving == null ? "<no settlement in range>" : serving.name())), false);
        source.sendSuccess(() -> Component.literal("  mode:    " + broker.mode().getSerializedName()
                + (broker.mode() == BrokerMode.BUY ? "  target " + broker.buyTarget() : "")), false);
        source.sendSuccess(() -> Component.literal("  filter:  "
                + (broker.filteredItem() == Items.AIR ? "<none>" : key(broker.filteredItem()))), false);
        source.sendSuccess(() -> Component.literal("  stored:  " + broker.vault().storedCount()
                + " / " + broker.vault().capacityFor(good)
                + (good == Items.AIR ? "" : " " + key(good))), false);
        source.sendSuccess(() -> Component.literal("  till:    " + broker.vault().coinValue()
                + " spurs [" + CoinPurse.describe(broker.vault().coinValue()) + "]"), false);
        source.sendSuccess(() -> Component.literal("  card:    "
                + (card < 0 ? "<none>" : card + " spurs available")), false);
        // Rotation and redstone are reported even though `status` usually already says so:
        // they are the two things an operator can check from the block itself, and a status
        // line that merely says "not turning" does not say whether it is stress or a lever.
        source.sendSuccess(() -> Component.literal("  power:   speed " + broker.getSpeed()
                + (broker.isOverStressed() ? " OVERSTRESSED" : "")
                + (broker.arrestedByRedstone() ? ", ARRESTED by redstone" : "")), false);
        source.sendSuccess(() -> Component.literal("  status:  " + broker.status()
                + (broker.statusDetail().isEmpty() ? "" : " - " + broker.statusDetail())), false);
        return 1;
    }

    // Forces one scan now. Deliberately runs the SAME BrokerTradeService.serve the tick calls,
    // including its redstone and rotation guards — a debug path that skipped them would prove
    // the trade works and say nothing about whether the block does.
    private static int run(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        MechanicalBrokerBlockEntity broker = brokerAt(source, pos);
        if (broker == null) {
            source.sendFailure(Component.literal("No Mechanical Broker at " + pos.toShortString()));
            return 0;
        }
        BrokerTradeService.serve(broker);
        source.sendSuccess(() -> Component.literal("Broker at " + pos.toShortString() + ": "
                + broker.status()
                + (broker.statusDetail().isEmpty() ? "" : " - " + broker.statusDetail())), true);
        return broker.status() == BrokerStatus.TRADED || broker.status() == BrokerStatus.PART_FUNDED ? 1 : 0;
    }

    private static int setMode(CommandContext<CommandSourceStack> context, BrokerMode mode)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        MechanicalBrokerBlockEntity broker = brokerAt(source, pos);
        if (broker == null) {
            source.sendFailure(Component.literal("No Mechanical Broker at " + pos.toShortString()));
            return 0;
        }
        broker.setMode(mode);
        source.sendSuccess(() -> Component.literal("Broker at " + pos.toShortString()
                + " set to " + mode.getSerializedName()), true);
        return 1;
    }

    private static int setTarget(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        MechanicalBrokerBlockEntity broker = brokerAt(source, pos);
        if (broker == null) {
            source.sendFailure(Component.literal("No Mechanical Broker at " + pos.toShortString()));
            return 0;
        }
        int requested = IntegerArgumentType.getInteger(context, "amount");
        broker.setBuyTarget(requested);
        int applied = broker.buyTarget();
        source.sendSuccess(() -> Component.literal("Broker at " + pos.toShortString()
                + " buy target " + applied
                // Surfaced loudly rather than trusted silently, the same way `/vendor` reports
                // a clamped price: a target quietly capped at the vault's real ceiling would
                // otherwise look like the command was ignored.
                + (applied == requested ? "" : "  (clamped from " + requested + ")")), true);
        return applied;
    }

    private static int setFilter(CommandContext<CommandSourceStack> context, ItemStack filter)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        MechanicalBrokerBlockEntity broker = brokerAt(source, pos);
        if (broker == null) {
            source.sendFailure(Component.literal("No Mechanical Broker at " + pos.toShortString()));
            return 0;
        }
        // Goes through the block entity's own setter, which goes through the same
        // FilteringBehaviour a player's value-box click does — so the refusals a player would
        // hit (currency, a list filter, changing the good while the vault is loaded) are the
        // refusals an operator hits, and this command cannot be used to reach a state the
        // block would not otherwise allow.
        if (!broker.setFilterFromCommand(filter == null ? ItemStack.EMPTY : filter)) {
            source.sendFailure(Component.literal("Broker at " + pos.toShortString()
                    + " refused that filter: currency and list filters are never accepted, and the"
                    + " good cannot be changed while the vault still holds "
                    + broker.vault().storedCount() + " " + key(broker.vault().storedGood())));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Broker at " + pos.toShortString() + " now deals in "
                + (broker.filteredItem() == Items.AIR ? "<nothing>" : key(broker.filteredItem()))), true);
        return 1;
    }

    private static String key(Item item) {
        return item == Items.AIR ? "<nothing>" : BuiltInRegistries.ITEM.getKey(item).toString();
    }
}
