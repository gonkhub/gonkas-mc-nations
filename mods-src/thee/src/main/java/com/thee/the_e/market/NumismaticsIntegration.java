package com.thee.the_e.market;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.theE;

import dev.ithundxr.createnumismatics.content.vendor.VendorBlockEntity;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// Optional Create: Numismatics integration (ECONOMY_DESIGN.md §8.2).
//
// Every entry point here checks isAvailable() first. Numismatics is a hard dependency of
// the *design*, not of the mod: the settlement registry and faucet interception must keep
// working in a dev environment without it, so nothing may touch a Numismatics class until
// the mod is confirmed present. Class loading is lazy, which is what makes the guard work
// - keep all direct references to VendorBridge behind it.
public final class NumismaticsIntegration {
    public static final String MODID = "numismatics";

    private NumismaticsIntegration() {
    }

    public static boolean isAvailable() {
        return ModList.get().isLoaded(MODID);
    }

    // ---- Bank cards -------------------------------------------------------------------
    //
    // The guarded face of BankBridge, so MarketTransaction can offer card payment without
    // naming a Numismatics class. Accounts are named by UUID for the same reason: a plain
    // java.util.UUID crosses the guard, a BankAccount would drag the class in with it.
    //
    // Without Numismatics every one of these answers "no card", which is honest rather than
    // merely safe — there are no accounts to spend from, and the coin path is untouched.

    // Which account, if any, should cover `spurs` for this player. Null means the purchase
    // has to come out of loose coins alone.
    @Nullable
    public static java.util.UUID payingAccount(
            @Nullable net.minecraft.world.entity.player.Player player, long spurs) {
        if (player == null || spurs <= 0L || !isAvailable()) {
            return null;
        }
        return BankBridge.payingAccount(player, spurs);
    }

    // Whether this stack is a Numismatics bank card at all. Used by the Mechanical Broker's
    // card slot, which has to reject non-cards before Numismatics is known to be present.
    public static boolean isCard(net.minecraft.world.item.ItemStack stack) {
        return !stack.isEmpty() && isAvailable() && BankBridge.isCard(stack);
    }

    // The account a card in a machine names — see BankBridge.accountOf on why possession of
    // the card is the authorisation on this path and no player is consulted.
    @Nullable
    public static java.util.UUID accountOf(net.minecraft.world.item.ItemStack card) {
        return card.isEmpty() || !isAvailable() ? null : BankBridge.accountOf(card);
    }

    // Pays spurs into an account. The caller must have destroyed the equivalent coin, or
    // taken the equivalent value out of a settlement treasury, in the same operation.
    public static void creditAccount(@Nullable java.util.UUID accountId, long spurs) {
        if (accountId != null && spurs > 0L && isAvailable()) {
            BankBridge.credit(accountId, spurs);
        }
    }

    // Every bank account's balance, or only players' own. Empty without Numismatics.
    public static java.util.Map<java.util.UUID, Long> balances(boolean playersOnly) {
        return isAvailable() ? BankBridge.balances(playersOnly) : java.util.Map.of();
    }

    public static long accountBalance(@Nullable java.util.UUID accountId) {
        return accountId == null || !isAvailable() ? 0L : BankBridge.balance(accountId);
    }

    // Charges an account named by payingAccount(). False means nothing was taken.
    public static boolean chargeAccount(@Nullable java.util.UUID accountId, long spurs) {
        return accountId != null && spurs > 0L && isAvailable() && BankBridge.deduct(accountId, spurs);
    }

    public static void refundAccount(@Nullable java.util.UUID accountId, long spurs) {
        if (accountId != null && spurs > 0L && isAvailable()) {
            BankBridge.refund(accountId, spurs);
        }
    }

    // Takes `spurs` from a player: loose coins first and a bank card for the rest, the way
    // MarketTransaction.buy takes a purchase (thee 1.72.0, #116). False, and nothing taken, when
    // they cannot cover it or there is no Numismatics to hold coin in.
    public static boolean charge(net.minecraft.server.level.ServerPlayer player, long spurs) {
        if (spurs <= 0L) {
            return true;
        }
        if (!isAvailable()) {
            return false;
        }
        final long fromCard = Math.max(0L, spurs - CoinPurse.totalSpurs(player.getInventory()));
        final java.util.UUID account = fromCard <= 0L ? null : payingAccount(player, fromCard);
        if (fromCard > 0L && (account == null || !chargeAccount(account, fromCard))) {
            return false;
        }
        if (!CoinPurse.withdraw(player.getInventory(), spurs - fromCard)) {
            refundAccount(account, fromCard);
            return false;
        }
        return true;
    }

    // The loose coin a player is carrying, in spurs. Zero without Numismatics.
    public static long carried(net.minecraft.server.level.ServerPlayer player) {
        return isAvailable() ? CoinPurse.totalSpurs(player.getInventory()) : 0L;
    }

    // Pays a player in coins (thee 1.65.0, #113): into their inventory, made up into the fewest
    // coins with whatever they already carry, and anything that does not fit dropped at their
    // feet. False without Numismatics - there is no coin to pay in - and then nothing is paid.
    public static boolean payPlayer(net.minecraft.server.level.ServerPlayer player, long spurs) {
        if (!isAvailable()) {
            return false;
        }
        if (spurs <= 0L) {
            return true;
        }
        final long unpaid = CoinPurse.depositConsolidated(player.getInventory(), spurs);
        if (unpaid > 0L) {
            final net.minecraft.world.SimpleContainer overflow = new net.minecraft.world.SimpleContainer(54);
            CoinPurse.deposit(overflow, unpaid);
            for (int slot = 0; slot < overflow.getContainerSize(); slot++) {
                final ItemStack stack = overflow.getItem(slot);
                if (!stack.isEmpty()) {
                    player.drop(stack, false);
                }
            }
        }
        player.getInventory().setChanged();
        return true;
    }

    // Harness only — see BankBridge's headless section. Null / EMPTY without Numismatics,
    // which is the caller's cue to say why the simulation cannot run rather than to run a
    // cardless one and report it as a pass.
    @Nullable
    public static java.util.UUID openTestAccount(java.util.UUID owner, long spurs) {
        return isAvailable() ? BankBridge.openTestAccount(owner, spurs) : null;
    }

    public static ItemStack boundCard(@Nullable java.util.UUID accountId) {
        return accountId == null || !isAvailable() ? ItemStack.EMPTY : BankBridge.boundCard(accountId);
    }

    public static void registerCommands(RegisterCommandsEvent event) {
        if (!isAvailable()) {
            theE.LOGGER.info("[{}] Numismatics not present; vendor pricing commands disabled", theE.MODID);
            return;
        }

        // Diagnostic surface for the §8.2 integration: read what a Vendor sells and what
        // it charges, and write a spur price onto it. The settlement pricing engine will
        // call the same VendorBridge methods once §6.4 consumption exists.
        event.getDispatcher().register(Commands.literal("vendor")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .executes(NumismaticsIntegration::inspect)
                        .then(Commands.argument("spurs", IntegerArgumentType.integer(0))
                                .executes(NumismaticsIntegration::setPrice))
                        .then(Commands.literal("sell")
                                .then(Commands.argument("item", ItemArgument.item(event.getBuildContext()))
                                        .executes(NumismaticsIntegration::setSelling)))));

        // Full settlement trade against a container — the exact server path the trade menu
        // will use, exposed as a command so it can be verified without a client session.
        event.getDispatcher().register(Commands.literal("market")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("settlement", com.mojang.brigadier.arguments.StringArgumentType.string())
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.literal("sell")
                                        .then(Commands.argument("item", ItemArgument.item(event.getBuildContext()))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                        .executes(context -> trade(context, true)))))
                                .then(Commands.literal("buy")
                                        .then(Commands.argument("item", ItemArgument.item(event.getBuildContext()))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                        .executes(context -> trade(context, false))))))));

        // Coin handling exercised against any container. A player's inventory is a
        // Container too, so this is the same code path real trades use — it just means the
        // money logic can be tested headlessly instead of only with a client open.
        event.getDispatcher().register(Commands.literal("coins")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .executes(NumismaticsIntegration::coinCount)
                        .then(Commands.literal("give")
                                .then(Commands.argument("spurs", IntegerArgumentType.integer(1))
                                        .executes(context -> coinMove(context, true))))
                        .then(Commands.literal("pay")
                                .then(Commands.argument("spurs", IntegerArgumentType.integer(1))
                                        .executes(context -> coinMove(context, false))))));

        // Player-facing, deliberately NOT under /coins - that whole tree requires permission
        // 2, which would gate this off from the regular players it's actually for. Reported
        // live: repeated small sales left growing loose stacks of spurs/bevels/cogs that
        // never combined into higher denominations (see CoinPurse.depositConsolidated for
        // why sales now fix this automatically going forward) - this is the on-demand tool
        // for tidying up a purse that already has the clutter, or after any other source of
        // coins (caravan payouts, initial funding) that doesn't go through a sale at all.
        event.getDispatcher().register(Commands.literal("purse")
                .then(Commands.literal("consolidate").executes(NumismaticsIntegration::consolidatePurse)));
    }

    private static int consolidatePurse(CommandContext<CommandSourceStack> context)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        var player = source.getPlayerOrException();
        long before = CoinPurse.totalSpurs(player.getInventory());
        CoinPurse.consolidate(player.getInventory());
        source.sendSuccess(() -> Component.literal(
                "Purse consolidated: " + before + " spurs [" + CoinPurse.describe(before) + "]"), false);
        return 1;
    }

    private static int inspect(CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        ServerLevel level = source.getLevel();

        VendorBlockEntity vendor = VendorBridge.vendorAt(level, pos);
        if (vendor == null) {
            source.sendFailure(Component.literal("No Numismatics Vendor at " + pos.toShortString()));
            return 0;
        }

        ItemStack selling = VendorBridge.sellingItem(vendor);
        source.sendSuccess(() -> Component.literal("Vendor at " + pos.toShortString()), false);
        source.sendSuccess(() -> Component.literal("  selling: "
                + (selling.isEmpty() ? "<nothing>" : selling.getCount() + "x " + selling.getItem())), false);
        source.sendSuccess(() -> Component.literal("  price:   " + VendorBridge.totalPriceInSpurs(vendor)
                + " spurs  [" + VendorBridge.describePrice(vendor) + "]"), false);
        return 1;
    }

    private static int trade(CommandContext<CommandSourceStack> context, boolean selling) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        String name = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "settlement");
        com.thee.the_e.settlement.Settlement settlement =
                com.thee.the_e.settlement.SettlementData.get(source.getServer()).byName(name);
        if (settlement == null) {
            source.sendFailure(Component.literal("No settlement named '" + name + "'"));
            return 0;
        }
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        Container purse = containerAt(source, pos);
        if (purse == null) {
            source.sendFailure(Component.literal("No container at " + pos.toShortString()));
            return 0;
        }

        var item = ItemArgument.getItem(context, "item").getItem();
        int count = IntegerArgumentType.getInteger(context, "count");
        MarketTransaction.Outcome outcome = selling
                ? MarketTransaction.sell(source.getServer(), settlement, purse, item, count)
                : MarketTransaction.buy(source.getServer(), settlement, purse, item, count);

        if (!outcome.ok()) {
            source.sendFailure(Component.literal("Trade refused: " + outcome.result()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(java.util.Locale.ROOT,
                "%s %d x %s %s %s for %d spurs [%s]; treasury now %d",
                selling ? "Sold" : "Bought", outcome.moved(), item,
                selling ? "to" : "from", settlement.name(),
                outcome.spurs(), CoinPurse.describe(outcome.spurs()), settlement.treasury())), true);
        return outcome.moved();
    }

    @Nullable
    private static Container containerAt(CommandSourceStack source, BlockPos pos) {
        return source.getLevel().getBlockEntity(pos) instanceof Container container ? container : null;
    }

    private static int coinCount(CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        Container container = containerAt(source, pos);
        if (container == null) {
            source.sendFailure(Component.literal("No container at " + pos.toShortString()));
            return 0;
        }
        long total = CoinPurse.totalSpurs(container);
        source.sendSuccess(() -> Component.literal(
                "Container holds " + total + " spurs  [" + CoinPurse.describe(total) + "]"), false);
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    private static int coinMove(CommandContext<CommandSourceStack> context, boolean giving) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        int spurs = IntegerArgumentType.getInteger(context, "spurs");
        Container container = containerAt(source, pos);
        if (container == null) {
            source.sendFailure(Component.literal("No container at " + pos.toShortString()));
            return 0;
        }

        if (giving) {
            long leftover = CoinPurse.deposit(container, spurs);
            EconomyBook.note(EconomyBook.Flow.OPERATOR, spurs - leftover);
            source.sendSuccess(() -> Component.literal("Paid in " + (spurs - leftover) + " spurs  ["
                    + CoinPurse.describe(spurs - leftover) + "]"
                    + (leftover > 0 ? "; " + leftover + " did not fit" : "")), true);
            return (int) (spurs - leftover);
        }

        if (!CoinPurse.withdraw(container, spurs)) {
            source.sendFailure(Component.literal("Insufficient funds: holds "
                    + CoinPurse.totalSpurs(container) + ", needs " + spurs));
            return 0;
        }
        EconomyBook.note(EconomyBook.Flow.OPERATOR, -spurs);
        long left = CoinPurse.totalSpurs(container);
        source.sendSuccess(() -> Component.literal("Took " + spurs + " spurs  [" + CoinPurse.describe(spurs)
                + "]; " + left + " remaining  [" + CoinPurse.describe(left) + "]"), true);
        return spurs;
    }

    private static int setSelling(CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");

        VendorBlockEntity vendor = VendorBridge.vendorAt(source.getLevel(), pos);
        if (vendor == null) {
            source.sendFailure(Component.literal("No Numismatics Vendor at " + pos.toShortString()));
            return 0;
        }

        ItemStack stack = ItemArgument.getItem(context, "item").createItemStack(1, false);
        VendorBridge.setSellingItem(vendor, stack);
        source.sendSuccess(() -> Component.literal("Vendor at " + pos.toShortString() + " now sells "
                + VendorBridge.sellingItem(vendor).getItem()), true);
        return 1;
    }

    private static int setPrice(CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        int spurs = IntegerArgumentType.getInteger(context, "spurs");

        VendorBlockEntity vendor = VendorBridge.vendorAt(source.getLevel(), pos);
        if (vendor == null) {
            source.sendFailure(Component.literal("No Numismatics Vendor at " + pos.toShortString()));
            return 0;
        }

        int applied = VendorBridge.setPriceInSpurs(vendor, spurs);
        source.sendSuccess(() -> Component.literal("Set vendor price to " + spurs + " spurs; block reports "
                + applied + "  [" + VendorBridge.describePrice(vendor) + "]"), true);
        // A mismatch means the block clamped a denomination - worth surfacing loudly
        // rather than silently trusting our own arithmetic.
        if (applied != spurs) {
            source.sendFailure(Component.literal("  NOTE: vendor clamped the requested price (" + spurs
                    + " -> " + applied + ")"));
        }
        return applied;
    }
}
