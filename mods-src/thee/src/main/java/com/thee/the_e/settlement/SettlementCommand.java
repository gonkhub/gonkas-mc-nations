package com.thee.the_e.settlement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.thee.the_e.debug.DebugLog;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.PricingEngine;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// Operator-facing control surface for the settlement registry (ECONOMY_DESIGN.md §6).
//
// This is deliberately admin-only (permission level 2). Player-facing settlement
// interaction happens in person at the settlement's market block per §6.3's no-remote-
// viewing rule; this command exists for setup, inspection and debugging, and must not
// become the player interface.
public final class SettlementCommand {
    private static final DynamicCommandExceptionType ERROR_UNKNOWN_SETTLEMENT =
            new DynamicCommandExceptionType(name -> Component.literal("No settlement named '" + name + "'"));
    private static final DynamicCommandExceptionType ERROR_DUPLICATE_NAME =
            new DynamicCommandExceptionType(name -> Component.literal("A settlement named '" + name + "' already exists"));
    private static final DynamicCommandExceptionType ERROR_MISSING_DIMENSION =
            new DynamicCommandExceptionType(id -> Component.literal("Settlement dimension '" + id + "' is not loaded"));

    // The stand-in buyer for `simulate buy ... card` (see simulateCard). A FIXED uuid, so the
    // scratch bank account it owns is the same one every run and can be zeroed afterwards
    // instead of littering the bank with one account per invocation.
    private static final com.mojang.authlib.GameProfile SIMULATED_BUYER = new com.mojang.authlib.GameProfile(
            UUID.nameUUIDFromBytes("thee:simulated-buyer".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            "thee_sim_buyer");

    // Whoever the `stolen` card really belongs to — anyone at all, so long as it is not the
    // buyer. Fixed for the same reason as the buyer's own uuid: one scratch account, reused.
    private static final UUID SOMEBODY_ELSE =
            UUID.nameUUIDFromBytes("thee:simulated-stranger".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_NAMES = (context, builder) -> {
        List<String> names = new ArrayList<>();
        for (Settlement settlement : SettlementData.get(context.getSource().getServer()).all()) {
            names.add(settlement.name());
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private SettlementCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher(), event.getBuildContext());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext buildContext) {
        dispatcher.register(node(buildContext));
    }

    // The operator half of the one command tree, as a NODE rather than its own root.
    //
    // `/settlement` and `/nation` used to be two separate trees for one subject, which
    // is most of why the system felt out of order: you created a settlement in one
    // tree and chartered it in the other. NationCommand now attaches this under
    // `/nation admin`, so there is a single tree, and this keeps its own permission
    // gate - everything in here is operator work, unlike the rest of `/nation`.
    public static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> node(
            CommandBuildContext buildContext) {
        return (Commands.literal("admin")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("list")
                        .executes(SettlementCommand::list))
                // NO create / bind / remove / abandon.
                //
                // A colony IS a settlement now: SettlementData.reconcileColonies notices a
                // town hall becoming a colony and registers the record, derives its id from
                // the colony so the two can never disagree, and retires records whose colony
                // is gone. There is nothing left for a player to create, bind or remove -
                // founding a colony is the only act, and Minecolonies already owns it.
                .then(Commands.literal("info")
                        .then(name().executes(SettlementCommand::info)))
                .then(Commands.literal("claim")
                        .then(name()
                                .executes(SettlementCommand::claim)
                                // Explicit-UUID form so ownership can be assigned to an offline
                                // player, and so the console/RCON has a usable path at all.
                                .then(Commands.argument("owner", UuidArgument.uuid())
                                        .executes(SettlementCommand::claimFor))))

                .then(Commands.literal("fund")
                        .then(name()
                                .then(Commands.argument("spurs", IntegerArgumentType.integer(1))
                                        .executes(SettlementCommand::fund))))
                // The founding grant again, for one colony (1.64.0, #108). It is one per player
                // and nothing a player does earns a second; this is the operator's repair.
                .then(Commands.literal("regrant")
                        .then(name().executes(SettlementCommand::regrant)))
                // Turn the running commentary on or off. `/settlement debug` alone reports
                // which channels are live.
                .then(Commands.literal("debug")
                        .executes(SettlementCommand::debugStatus)
                        .then(Commands.literal("on").executes(context -> debugAll(context, true)))
                        .then(Commands.literal("off").executes(context -> debugAll(context, false)))
                        .then(Commands.argument("channel", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    for (DebugLog.Channel channel : DebugLog.Channel.values()) {
                                        builder.suggest(channel.id());
                                    }
                                    return builder.buildFuture();
                                })
                                .then(Commands.literal("on").executes(context -> debugChannel(context, true)))
                                .then(Commands.literal("off").executes(context -> debugChannel(context, false)))))
                // Debug: force a project rollover. Waiting for a natural completion means
                // sprinting a multi-day project, which is far too slow to test the thing
                // that actually matters about rollover — that it does NOT crater supply.
                // Debug: run a REAL trade against a scratch container, coins and all.
                .then(Commands.literal("simulate")
                        .then(name()
                                .then(Commands.literal("sell")
                                        .then(Commands.argument("item", ItemArgument.item(buildContext))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                        .executes(context -> simulate(context, true)))))
                                .then(Commands.literal("buy")
                                        .then(Commands.argument("item", ItemArgument.item(buildContext))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                        .executes(context -> simulate(context, false))
                                                        // Optional purse size, so a REFUSED buy can be
                                                        // exercised headlessly. Without it the scratch
                                                        // purse is always funded past any price and the
                                                        // "cannot afford" branch had no coverage at all.
                                                        .then(Commands.argument("spurs",
                                                                        IntegerArgumentType.integer(0))
                                                                .executes(context -> simulate(context, false))
                                                                // ... and the same buy again with a
                                                                // Numismatics bank card in the buyer's
                                                                // pocket, `bank` spurs behind it. Both
                                                                // purses are stated, so coins-only and
                                                                // coins-plus-card are a straight A/B.
                                                                .then(Commands.literal("card")
                                                                        .then(Commands.argument("bank",
                                                                                        IntegerArgumentType.integer(0))
                                                                                .executes(context -> simulateCard(context, false))
                                                                                // The same card, on an account the buyer
                                                                                // is NOT authorised on. Must refuse: a
                                                                                // card is a credential, and finding one
                                                                                // cannot be enough to spend the money
                                                                                // behind it.
                                                                                .then(Commands.literal("stolen")
                                                                                        .executes(context -> simulateCard(context, true)))))))))))
                // Debug: pretend this settlement's stock has been sitting untouched for N
                // days, so §6.3d spoilage can be observed without running the ticks.
                .then(Commands.literal("age")
                        .then(name()
                                .then(Commands.argument("days", IntegerArgumentType.integer(1, 1000))
                                        .executes(SettlementCommand::age))))
                // Debug: force a settlement's decay check right now, bypassing the once-a-day
                // gate (§6.2) — grace periods run to hundreds of in-game days, far too slow to
                // wait out for real even with /tick rate.
                // Debug: wind lastMaintainedTick back N days, so "already under threshold for
                // most of the grace period" can be set up without actually holding the
                // settlement under threshold for that long first.
                // Township production slot (§6.2a's companion feature). The normal player
                .then(Commands.literal("caravan")
                        .then(Commands.literal("list").executes(SettlementCommand::caravanList))
                        // Staging jobs (§6.6 staging phase): matched trades that have
                        // withdrawn goods/payment but are not yet a travelling Caravan.
                        .then(Commands.literal("jobs").executes(SettlementCommand::caravanJobs))
                        .then(Commands.literal("send")
                                .then(settlementArg("from")
                                        .then(settlementArg("to")
                                                .then(Commands.argument("item", ItemArgument.item(buildContext))
                                                        .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                                .executes(SettlementCommand::caravanSend))))))
                        // Debug: force a RELAY (bridged) trade, the one path with no natural
                        // scan trigger a command can easily set up on demand — bridge pairs
                        // only get discovered organically once real project demand lines up
                        // two settlements neither of which can reach the other. Same
                        // stageRelay() the automatic bridge scan itself uses.
                        .then(Commands.literal("sendvia")
                                .then(settlementArg("bridge")
                                        .then(settlementArg("from")
                                                .then(settlementArg("to")
                                                        .then(Commands.argument("item", ItemArgument.item(buildContext))
                                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                                        .executes(SettlementCommand::caravanSendVia))))))))
                // Attaches a settlement to the Minecolonies colony it stands in, which is what
                // gives it a store. Charter does this automatically; this exists for the two
                // cases charter cannot cover — a settlement that predates the one-store
                // collapse, and one chartered on ground a colony only claimed afterwards.

                // Who this settlement can trade with, and WHY — in range, by rail, or
                // through a bridge. The only way to see whether a railway actually produced
                // a trade route, which is otherwise invisible until a caravan happens to
                // clear the minimum load.
                .then(Commands.literal("routes")
                        .then(name().executes(SettlementCommand::routes)))
                // What this settlement's colony is short of, which is now market demand and
                // caravan orders both. The only way to see the shopping list the economy is
                // reacting to.
                .then(Commands.literal("requests")
                        .then(name().executes(SettlementCommand::requests)))
                .then(Commands.literal("price")
                        .then(name()
                                .then(Commands.argument("item", ItemArgument.item(buildContext))
                                        .executes(context -> price(context, 1))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                .executes(context -> price(context,
                                                        IntegerArgumentType.getInteger(context, "count")))))))
                .then(Commands.literal("trade")
                        .then(name()
                                .then(Commands.literal("sell")
                                        .then(Commands.argument("item", ItemArgument.item(buildContext))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                        .executes(context -> trade(context,
                                                                PricingEngine.Direction.SELL_TO_SETTLEMENT)))))
                                .then(Commands.literal("buy")
                                        .then(Commands.argument("item", ItemArgument.item(buildContext))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                        .executes(context -> trade(context,
                                                                PricingEngine.Direction.BUY_FROM_SETTLEMENT)))))))
                .then(Commands.literal("deposit")
                        .then(name()
                                .then(Commands.argument("item", ItemArgument.item(buildContext))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                .executes(context -> transfer(context, true))))))
                .then(Commands.literal("withdraw")
                        .then(name()
                                .then(Commands.argument("item", ItemArgument.item(buildContext))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1))
                                                .executes(context -> transfer(context, false)))))));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> name() {
        return settlementArg("name");
    }

    // Caravan commands need two settlement arguments, and Brigadier requires distinct
    // argument names within one branch.
    private static RequiredArgumentBuilder<CommandSourceStack, String> settlementArg(String argName) {
        return Commands.argument(argName, StringArgumentType.string()).suggests(SUGGEST_NAMES);
    }

    private static Settlement resolve(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return resolveNamed(context, "name");
    }

    private static Settlement resolveNamed(CommandContext<CommandSourceStack> context, String argName)
            throws CommandSyntaxException {
        String name = StringArgumentType.getString(context, argName);
        Settlement settlement = SettlementData.get(context.getSource().getServer()).byName(name);
        if (settlement == null) {
            throw ERROR_UNKNOWN_SETTLEMENT.create(name);
        }
        return settlement;
    }

    private static int list(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        SettlementData data = SettlementData.get(source.getServer());
        if (data.count() == 0) {
            source.sendSuccess(() -> Component.literal("No settlements chartered."), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal(data.count() + " settlement(s):"), false);
        for (Settlement settlement : data.all()) {
            source.sendSuccess(() -> Component.literal(" - " + summarize(source.getServer(), settlement)), false);
        }
        return data.count();
    }

    private static int create(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        String name = StringArgumentType.getString(context, "name");
        SettlementData data = SettlementData.get(source.getServer());
        if (data.byName(name) != null) {
            throw ERROR_DUPLICATE_NAME.create(name);
        }
        BlockPos center = BlockPos.containing(source.getPosition());
        Settlement settlement = data.create(name, source.getLevel().dimension(), center);
        // Same endowment the player charter path gives: funds, starting stock and a first
        // project. An operator-created settlement has to be the same object players get,
        // or testing against it proves nothing.
        com.thee.the_e.market.CharterService.endow(settlement, source.getLevel());
        source.sendSuccess(() -> Component.literal("Chartered " + summarize(source.getServer(), settlement)), true);
        return 1;
    }

    private static int debugStatus(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        var enabled = DebugLog.enabledFor(player);
        StringBuilder out = new StringBuilder("debug channels: ");
        for (DebugLog.Channel channel : DebugLog.Channel.values()) {
            out.append(channel.id()).append(enabled.contains(channel) ? " ON  " : " off  ");
        }
        context.getSource().sendSuccess(() -> Component.literal(out.toString().trim()), false);
        context.getSource().sendSuccess(() -> Component.literal(
                "use: /nation admin debug on | off | <channel> on|off"), false);
        return enabled.size();
    }

    private static int debugAll(CommandContext<CommandSourceStack> context, boolean on)
            throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        DebugLog.setAll(player, on);
        context.getSource().sendSuccess(() -> Component.literal(
                "all mod debug channels " + (on ? "ON" : "off")), false);
        return on ? 1 : 0;
    }

    private static int debugChannel(CommandContext<CommandSourceStack> context, boolean on)
            throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(context, "channel");
        for (DebugLog.Channel channel : DebugLog.Channel.values()) {
            if (channel.id().equalsIgnoreCase(name)) {
                DebugLog.toggle(player, channel, on);
                context.getSource().sendSuccess(() -> Component.literal(
                        "debug " + channel.id() + " " + (on ? "ON" : "off")), false);
                return 1;
            }
        }
        context.getSource().sendFailure(Component.literal("no such debug channel: " + name));
        return 0;
    }

    // Runs a real MarketTransaction against a scratch container and reports the coins that
    // actually moved, alongside the raw quote.
    //
    // This exists because `/settlement trade` calls PricingEngine directly and prints an
    // unrounded double, saying "coins NOT transferred" — so it exercises the price CURVE
    // but never the money path. That left `MarketTransaction` and `CoinPurse` — where the
    // spurs are actually counted, floored and ceiled — with no headless coverage at all,
    // and it is exactly where the §6.3e rounding exploit lived: a stick asking 0.26 spurs
    // rounded to a cost of zero, and no harness could see it.
    //
    // The container is a throwaway seeded with goods (for a sell) or coins (for a buy), so
    // nothing in the world is touched and the numbers are the real ones.
    private static int simulate(CommandContext<CommandSourceStack> context, boolean selling)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        Item item = ItemArgument.getItem(context, "item").getItem();
        int count = IntegerArgumentType.getInteger(context, "count");

        SimpleContainer purse = new SimpleContainer(64);
        if (selling) {
            int remaining = count;
            int maxStack = new ItemStack(item).getMaxStackSize();
            for (int slot = 0; slot < purse.getContainerSize() && remaining > 0; slot++) {
                int put = Math.min(remaining, maxStack);
                purse.setItem(slot, new ItemStack(item, put));
                remaining -= put;
            }
        } else {
            // Enough money that "cannot afford" never masks a pricing result — unless a purse
            // size is given explicitly, which is how the refusal path itself gets tested.
            long funds = 1_000_000L;
            try {
                funds = IntegerArgumentType.getInteger(context, "spurs");
            } catch (IllegalArgumentException noSuchArgument) {
                // argument omitted; keep the default
            }
            com.thee.the_e.market.CoinPurse.deposit(purse, funds);
        }

        long before = com.thee.the_e.market.CoinPurse.totalSpurs(purse);
        var outcome = selling
                ? com.thee.the_e.market.MarketTransaction.sell(source.getServer(), settlement, purse, item, count)
                : com.thee.the_e.market.MarketTransaction.buy(source.getServer(), settlement, purse, item, count);
        long after = com.thee.the_e.market.CoinPurse.totalSpurs(purse);

        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s %s %d x %s: result=%s moved=%d spurs=%+d (purse %d -> %d), treasury now %d",
                settlement.name(), selling ? "buys" : "sells", count,
                BuiltInRegistries.ITEM.getKey(item), outcome.result(), outcome.moved(),
                after - before, before, after, settlement.treasury())), true);
        return outcome.moved();
    }

    // The same real purchase, made by a buyer carrying a bound Numismatics bank card
    // (MarketTransaction.buy's `payer`). Coins go first and the card covers the shortfall,
    // so seeding both purses explicitly makes the split visible: coins should fall to zero
    // before a single spur leaves the account.
    //
    // A FakePlayer rather than a scratch chest, because a card is a CREDENTIAL — the account
    // has to authorise somebody, and a chest is nobody. It is the same ServerPlayer type the
    // real menu path passes, so this exercises the actual code rather than a parallel copy.
    // Nothing is left behind: the buyer's inventory and the scratch account are both emptied
    // afterwards, so a second run starts exactly where the first did.
    //
    // `stolen` puts the account in somebody else's name, leaving the buyer holding a card
    // they are not authorised on — the one case where a card in an inventory must NOT pay.
    private static int simulateCard(CommandContext<CommandSourceStack> context, boolean stolen)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        Item item = ItemArgument.getItem(context, "item").getItem();
        int count = IntegerArgumentType.getInteger(context, "count");
        int coins = IntegerArgumentType.getInteger(context, "spurs");
        int bank = IntegerArgumentType.getInteger(context, "bank");

        if (!com.thee.the_e.market.NumismaticsIntegration.isAvailable()) {
            source.sendFailure(Component.literal("Numismatics is not loaded; there are no bank accounts to spend."));
            return 0;
        }

        net.neoforged.neoforge.common.util.FakePlayer buyer =
                net.neoforged.neoforge.common.util.FakePlayerFactory.get(source.getLevel(), SIMULATED_BUYER);
        buyer.getInventory().clearContent();
        com.thee.the_e.market.CoinPurse.deposit(buyer.getInventory(), coins);
        UUID owner = stolen ? SOMEBODY_ELSE : buyer.getUUID();
        UUID account = com.thee.the_e.market.NumismaticsIntegration.openTestAccount(owner, bank);
        buyer.getInventory().add(com.thee.the_e.market.NumismaticsIntegration.boundCard(account));

        long coinsBefore = com.thee.the_e.market.CoinPurse.totalSpurs(buyer.getInventory());
        long bankBefore = com.thee.the_e.market.NumismaticsIntegration.accountBalance(account);
        var outcome = com.thee.the_e.market.MarketTransaction.buy(
                source.getServer(), settlement, buyer.getInventory(), item, count, buyer);
        long coinsAfter = com.thee.the_e.market.CoinPurse.totalSpurs(buyer.getInventory());
        long bankAfter = com.thee.the_e.market.NumismaticsIntegration.accountBalance(account);
        int delivered = 0;
        for (int slot = 0; slot < buyer.getInventory().getContainerSize(); slot++) {
            ItemStack stack = buyer.getInventory().getItem(slot);
            if (stack.is(item)) {
                delivered += stack.getCount();
            }
        }

        final int got = delivered;
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s sells %d x %s to a card holder: result=%s moved=%d got=%d spurs=%d "
                        + "(coins %d -> %d, bank %d -> %d, of which %d on the card), treasury now %d",
                settlement.name(), count, BuiltInRegistries.ITEM.getKey(item), outcome.result(),
                outcome.moved(), got, outcome.spurs(), coinsBefore, coinsAfter, bankBefore, bankAfter,
                outcome.fromCard(), settlement.treasury())), true);

        buyer.getInventory().clearContent();
        com.thee.the_e.market.NumismaticsIntegration.openTestAccount(owner, 0L);
        return outcome.moved();
    }

    // Winds every freshness clock on this settlement back by N days.
    //
    // Exists because the alternative is unworkable: spoilage, trade-pressure decay and
    // foreclosure are all measured against `getGameTime()`, and **`/time add` does not
    // move `getGameTime()`** — it only calls `setDayTime`, so it moves the sun and nothing
    // else. The genuine ways to advance the clock are `/tick sprint <ticks>`, which really
    // does run the ticks, and this, which fakes only the bookkeeping and is instant.
    private static int age(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        int days = IntegerArgumentType.getInteger(context, "days");
        SettlementData.get(source.getServer()).stock(settlement)
                .ageFreshness(days * 24000L, source.getServer().overworld().getGameTime());
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s: every good now reads as %d day(s) since anyone last bought it "
                        + "(trade pressure and project timers are NOT aged — use /tick sprint for those)",
                settlement.name(), days)), true);
        return days;
    }

    private static int info(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        source.sendSuccess(() -> Component.literal(summarize(source.getServer(), settlement)), false);
        source.sendSuccess(() -> Component.literal("  village type: "
                + (settlement.villageType().isEmpty() ? "generic" : settlement.villageType())), false);
        int housing = com.thee.the_e.market.TreasuryService.housing(source.getServer(), settlement);
        source.sendSuccess(() -> Component.literal("  population (colony citizens): " + housing), false);
        // Hunger (market.Famine): how fed the colony's citizens are, and the food price it
        // puts on this colony's market.
        source.sendSuccess(() -> Component.literal("  "
                + com.thee.the_e.market.Famine.describe(source.getServer(), settlement)), false);
        source.sendSuccess(() -> Component.literal("  last maintained at tick " + settlement.lastMaintainedTick()), false);

        List<Settlement.Standing> board = settlement.reputation();
        if (board.isEmpty()) {
            source.sendSuccess(() -> Component.literal("  contributors: none yet"), false);
        } else {
            source.sendSuccess(() -> Component.literal("  contributors:"), false);
            int rank = 1;
            for (Settlement.Standing standing : board) {
                if (rank > 10) {
                    break;
                }
                int position = rank++;
                source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "    #%d %s%s - %.1f%% of everything built here (%s lifetime, %s to spend)",
                        position, standing.name(), standing.settlement() ? " (town)" : "",
                        settlement.contributionShare(standing) * 100.0D,
                        DebugLog.spurs(standing.lifetime()), DebugLog.spurs(standing.balance()))), false);
            }
        }
        long now = source.getServer().overworld().getGameTime();
        final String level = com.thee.the_e.colony.ColonyLevel.key(source.getServer(), settlement);
        var treasuryCfg = com.thee.the_e.market.MarketData.config().treasury();
        // NO PASSIVE INCOME LINE. There is no passive income: a settlement's treasury is
        // what it has EARNED by selling, and the two factors still shown are reported because
        // they both feed PRICING (PricingEngine's settlement nudge), not income.
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "  treasury: %d spurs  |  activity %.2f x housing %.2f (price nudge)",
                settlement.treasury(),
                com.thee.the_e.market.TreasuryService.activityFactor(settlement, treasuryCfg, now),
                treasuryCfg.housingFactor(housing))), false);
        // The town hall level is what every table is keyed on now that tier is gone, and the
        // border it buys is the thing a player will want to see here.
        final int radius = com.thee.the_e.market.MarketData.config().tiers()
                .radiusFor(Integer.parseInt(level));
        source.sendSuccess(() -> Component.literal("  town hall level: " + level
                + (radius < 0 ? "" : "  (border " + radius + " chunks)")), false);
        Map<Item, Integer> inventory =
                SettlementData.get(source.getServer()).stock(settlement).contents();
        if (inventory.isEmpty()) {
            source.sendSuccess(() -> Component.literal("  inventory: empty"), false);
        } else {
            source.sendSuccess(() -> Component.literal("  inventory:"), false);
            inventory.forEach((item, count) -> source.sendSuccess(
                    () -> Component.literal("    " + BuiltInRegistries.ITEM.getKey(item) + " x" + count), false));
        }
        return 1;
    }

    private static int claim(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        return assignOwner(context, player.getUUID(), player.getName().getString());
    }

    private static int claimFor(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        UUID owner = UuidArgument.getUuid(context, "owner");
        return assignOwner(context, owner, owner.toString());
    }

    private static int assignOwner(CommandContext<CommandSourceStack> context, UUID owner, String label)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        settlement.setOwner(owner);
        // Claiming resets the decay clock that drives foreclosure (§6.2).
        settlement.markMaintained(source.getServer().overworld().getGameTime());
        source.sendSuccess(() -> Component.literal(label + " now owns " + settlement.name()), true);
        return 1;
    }

    private static int abandon(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        settlement.setOwner(null);
        source.sendSuccess(() -> Component.literal(settlement.name() + " is now unowned"), true);
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        SettlementData.get(source.getServer()).remove(settlement.id());
        source.sendSuccess(() -> Component.literal("Removed settlement " + settlement.name()), true);
        return 1;
    }

    // Admin top-up of a settlement's coin reserve. How a settlement legitimately EARNS
    // coins is still an open design question — this exists so the trade path can be
    // exercised, not as the intended supply route.
    private static int fund(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        int spurs = IntegerArgumentType.getInteger(context, "spurs");
        settlement.addTreasury(spurs);
        com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.OPERATOR, spurs);
        source.sendSuccess(() -> Component.literal(settlement.name() + " treasury is now "
                + settlement.treasury() + " spurs"), true);
        return spurs;
    }

    private static int regrant(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        long paid = com.thee.the_e.market.Economy.regrant(source.getServer(),
                SettlementData.get(source.getServer()), settlement);
        if (paid <= 0L) {
            source.sendFailure(Component.literal(
                    "No founding grant to pay: the economy is off or founding_grant is 0"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(settlement.name() + " was paid the founding grant again: "
                + paid + " spurs, treasury now " + settlement.treasury()), true);
        return 1;
    }

    // Forces a trade between two settlements (§6.6). Routed through stageDirect(), the same
    // staging path the automatic scan uses — NOT the old immediate dispatch() — so this
    // command exercises and reports on the real thing a player would see, not a bypassed
    // shortcut that no longer reflects how a caravan actually leaves in the live game.
    // dispatch() itself is untouched and still exists, just unreferenced from here.
    private static int caravanSend(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement from = resolveNamed(context, "from");
        Settlement to = resolveNamed(context, "to");
        Item item = ItemArgument.getItem(context, "item").getItem();
        int count = IntegerArgumentType.getInteger(context, "count");

        SettlementData data = SettlementData.get(source.getServer());
        long gameTime = source.getServer().overworld().getGameTime();
        CaravanService.Dispatch dispatch = CaravanService.stageDirect(source.getServer(), data, from, from, to,
                item, count, gameTime);

        switch (dispatch.result()) {
            case SAME_SETTLEMENT -> {
                source.sendFailure(Component.literal("Origin and destination are the same settlement"));
                return 0;
            }
            case NOTHING_TO_SEND -> {
                source.sendFailure(Component.literal(from.name() + " holds no "
                        + BuiltInRegistries.ITEM.getKey(item)));
                return 0;
            }
            case OVER_PRICE_CAP -> {
                source.sendFailure(Component.literal("Over the price cap the buyer's order set"));
                return 0;
            }
            case MAYOR_BUDGET_SPENT -> {
                source.sendFailure(Component.literal(to.name() + "'s mayor has spent its budget for today"));
                return 0;
            }
            case BUYER_CANNOT_AFFORD -> {
                source.sendFailure(Component.literal(to.name() + " cannot afford this - needs "
                        + DebugLog.spurs(dispatch.payment()) + " spurs"));
                return 0;
            }
            // Must be spelled out rather than left to `default`, which reports SUCCESS: a
            // refused shipment reported as "Staged: 0 x wheat" is worse than no message.
            case NO_STATION -> {
                source.sendFailure(Component.literal(
                        "One end has no caravan station - a colony needs one to trade "
                                + "(see /station list)"));
                return 0;
            }
            default -> {
                int distance = CaravanService.distanceBetween(from, to);
                source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "Staged: %d x %s from %s to %s (%d blocks, ~%.1f game days once provisioned - "
                                + "see /nation admin caravan jobs)",
                        dispatch.shipped(), BuiltInRegistries.ITEM.getKey(item), from.name(), to.name(),
                        distance, dispatch.travelTicks() / 24000.0D)), true);
                return dispatch.shipped();
            }
        }
    }

    private static int caravanList(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        SettlementData data = SettlementData.get(source.getServer());
        List<Caravan> caravans = data.caravans();
        if (caravans.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No caravans in transit."), false);
            return 0;
        }

        long gameTime = source.getServer().overworld().getGameTime();
        source.sendSuccess(() -> Component.literal(caravans.size() + " caravan(s) in transit:"), false);
        for (Caravan caravan : caravans) {
            Settlement from = data.byId(caravan.originId());
            Settlement to = data.byId(caravan.destinationId());
            long remaining = caravan.ticksRemaining(gameTime);
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    " - %s -> %s, %d item(s), %s",
                    from == null ? "<gone>" : from.name(),
                    to == null ? "<gone>" : to.name(),
                    caravan.totalCargo(),
                    remaining == 0L ? "ARRIVED (unloading)" : remaining + " ticks out")), false);
        }
        return caravans.size();
    }

    // Debug: forces a bridged (relay) trade through an explicit third settlement, exactly
    // as CaravanService.stageRelay prices it for the automatic bridge scan — buyer pays
    // goods + relay fee together, the fee sits reserved on the job rather than being
    // credited to the bridge immediately (see CaravanService.promoteToTransit for where it
    // actually lands). No reachability check here on purpose: this command is for
    // exercising the pricing/fee-deferral path on demand, not for reproducing the scan's
    // own "can this bridge actually reach both ends" discovery logic.
    private static int caravanSendVia(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement bridge = resolveNamed(context, "bridge");
        Settlement from = resolveNamed(context, "from");
        Settlement to = resolveNamed(context, "to");
        Item item = ItemArgument.getItem(context, "item").getItem();
        int count = IntegerArgumentType.getInteger(context, "count");

        SettlementData data = SettlementData.get(source.getServer());
        long gameTime = source.getServer().overworld().getGameTime();
        CaravanService.Dispatch dispatch = CaravanService.stageRelay(source.getServer(), data, bridge, from, to,
                item, count, gameTime);

        switch (dispatch.result()) {
            case SAME_SETTLEMENT -> {
                source.sendFailure(Component.literal("Origin and destination are the same settlement"));
                return 0;
            }
            case NOTHING_TO_SEND -> {
                source.sendFailure(Component.literal(from.name() + " holds no "
                        + BuiltInRegistries.ITEM.getKey(item)));
                return 0;
            }
            case OVER_PRICE_CAP -> {
                source.sendFailure(Component.literal("Over the price cap the buyer's order set"));
                return 0;
            }
            case MAYOR_BUDGET_SPENT -> {
                source.sendFailure(Component.literal(to.name() + "'s mayor has spent its budget for today"));
                return 0;
            }
            case BUYER_CANNOT_AFFORD -> {
                source.sendFailure(Component.literal(to.name() + " cannot afford this (goods + relay fee) - needs "
                        + DebugLog.spurs(dispatch.payment()) + " spurs"));
                return 0;
            }
            default -> {
                source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "Staged via %s: %d x %s from %s to %s, buyer paying %s spurs total "
                                + "(fee reserved, not yet credited to %s) - see /nation admin caravan jobs",
                        bridge.name(), dispatch.shipped(), BuiltInRegistries.ITEM.getKey(item), from.name(),
                        to.name(), DebugLog.spurs(dispatch.payment()), bridge.name())), true);
                return dispatch.shipped();
            }
        }
    }

    // Staging jobs (§6.6 staging phase) — matched trades that have already withdrawn goods
    // and payment but have not yet become a travelling Caravan. Distinct from
    // `caravan list` above, which only shows Caravans that have actually departed.
    private static int caravanJobs(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        SettlementData data = SettlementData.get(source.getServer());
        List<CaravanJob> jobs = data.stagingJobs();
        if (jobs.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No jobs staging."), false);
            return 0;
        }

        var stagingConfig = MarketData.config().caravanStaging();
        source.sendSuccess(() -> Component.literal(jobs.size() + " job(s) staging:"), false);
        for (CaravanJob job : jobs) {
            Settlement origin = data.byId(job.originId());
            Settlement destination = data.byId(job.trueDestinationId());
            int required = CaravanService.provisionsRequired(data, job, stagingConfig);
            // What the hauler is paid on completion: freight, plus the relay fee on a bridged job.
            long payout = job.freight() + job.courierReward();
            int distance = origin == null || destination == null
                    ? 0 : CaravanService.distanceBetween(origin, destination);
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    " - %s [%s] %s -> %s, %d x %s, pays %s spurs (%s freight over %d blocks%s), "
                            + "provisioned %d/%d",
                    job.id().toString().substring(0, 8),
                    job.finalDestinationId().isPresent() ? "relay" : "direct",
                    origin == null ? "<gone>" : origin.name(),
                    destination == null ? "<gone>" : destination.name(),
                    job.amount(), BuiltInRegistries.ITEM.getKey(job.item()).getPath(),
                    DebugLog.spurs(payout), DebugLog.spurs(job.freight()), distance,
                    job.courierReward() > 0L
                            ? " + " + DebugLog.spurs(job.courierReward()) + " relay fee" : "",
                    job.provisioned(), required)), false);
        }
        return jobs.size();
    }

    // Inspection only: quotes both directions without moving anything.
    private static int price(CommandContext<CommandSourceStack> context, int count) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        Item item = ItemArgument.getItem(context, "item").getItem();

        PricingEngine.Quote sell = PricingEngine.quote(source.getServer(), settlement, item, count,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        PricingEngine.Quote buy = PricingEngine.quote(source.getServer(), settlement, item, count,
                PricingEngine.Direction.BUY_FROM_SETTLEMENT);
        if (sell == null && buy == null) {
            source.sendFailure(Component.literal(
                    settlement.name() + " does not deal in " + BuiltInRegistries.ITEM.getKey(item)));
            return 0;
        }

        PricingEngine.Quote reference = sell != null ? sell : buy;
        source.sendSuccess(() -> Component.literal(settlement.name() + " / "
                + BuiltInRegistries.ITEM.getKey(item) + " x" + count), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "  stock %d, demand %.2f/day",
                SettlementData.get(source.getServer()).stock(settlement).count(item),
                reference.demandPerDay())), false);
        source.sendSuccess(() -> Component.literal("  pays out " + describe(sell)), false);
        source.sendSuccess(() -> Component.literal("  charges  " + describe(buy)), false);
        // Shown only when this settlement's OWN project bill lists the item, because that is
        // the only case where the two numbers differ - and when they do, the gap is worth
        // seeing. It is what the settlement pays for stock it is merely passing through
        // (broker.BrokerTradeService's merchant leg, MarketTransaction.sellAtStandardPrice),
        // and it is otherwise impossible to observe from outside: every attempt to infer it
        // by comparing two real trades is confounded by marginal pricing, since the first
        // trade moves the price the second is quoted against.
        if (PricingEngine.onProjectBill(source.getServer(), settlement, item)) {
            PricingEngine.Quote standard = PricingEngine.quote(source.getServer(), settlement, item,
                    count, PricingEngine.Direction.SELL_TO_SETTLEMENT, false);
            source.sendSuccess(() -> Component.literal(
                    "  standard " + describe(standard) + "   (no project-bill premium)"), false);
        }
        return 1;
    }

    private static String describe(@Nullable PricingEngine.Quote quote) {
        if (quote == null || quote.isEmpty()) {
            return "-- (none available)";
        }
        String line = String.format(Locale.ROOT, "%.1f total, avg %.2f/ea (%.2f -> %.2f)",
                quote.total(), quote.averageUnit(), quote.firstUnit(), quote.lastUnit());
        return quote.filled() < quote.requested()
                ? line + " for only " + quote.filled() + " of " + quote.requested()
                : line;
    }

    // Moves goods and banks the price pressure. Currency is NOT transferred: how
    // payment happens is still open (§8.2 question 13), so this reports the coin value
    // rather than settling it.
    private static int trade(CommandContext<CommandSourceStack> context, PricingEngine.Direction direction)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        Item item = ItemArgument.getItem(context, "item").getItem();
        int count = IntegerArgumentType.getInteger(context, "count");

        PricingEngine.Quote quote = PricingEngine.execute(source.getServer(), settlement, item, count, direction);
        if (quote == null) {
            source.sendFailure(Component.literal(
                    settlement.name() + " does not deal in " + BuiltInRegistries.ITEM.getKey(item)));
            return 0;
        }
        if (quote.isEmpty()) {
            final com.thee.the_e.stock.SettlementStock store =
                    SettlementData.get(source.getServer()).stock(settlement);
            source.sendFailure(Component.literal(direction == PricingEngine.Direction.SELL_TO_SETTLEMENT
                    ? settlement.name() + " has no room (" + store.totalStored() + "/"
                            + store.capacity() + ")"
                    : settlement.name() + " has no " + BuiltInRegistries.ITEM.getKey(item) + " to sell"));
            return 0;
        }

        boolean selling = direction == PricingEngine.Direction.SELL_TO_SETTLEMENT;
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s %d x %s %s %s for %.1f coins (avg %.2f/ea); coins NOT transferred",
                selling ? "Sold" : "Bought",
                quote.filled(),
                BuiltInRegistries.ITEM.getKey(item),
                selling ? "to" : "from",
                settlement.name(),
                quote.total(),
                quote.averageUnit())), true);
        return quote.filled();
    }

    // The colony's unmet requests, with what each one is now doing to the market.
    //
    // Reports the PRICE EFFECT alongside the quantity, because a raw count does not tell a
    // player whether anything is actually happening. Demand is what moves price here, so the
    // daily rate the request contributes is the number that matters.
    private static int requests(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        var wanted = com.thee.the_e.colony.ColonyDemand.requests(source.getServer(), settlement);
        if (wanted.isEmpty()) {
            source.sendSuccess(() -> Component.literal(settlement.name()
                    + ": its colony is asking for nothing that it cannot supply itself"
                    + " (or it has no colony behind it)"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal(settlement.name()
                + ": colony requests nobody inside it can fill"), false);
        for (var entry : wanted.entrySet()) {
            double perDay = com.thee.the_e.colony.ColonyDemand.perDay(
                    source.getServer(), settlement, entry.getKey());
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "  %-32s %6d  (+%.1f/day demand)",
                    BuiltInRegistries.ITEM.getKey(entry.getKey()), entry.getValue(), perDay)), false);
        }
        return wanted.size();
    }

    // Every settlement this one could trade with, and which of the three reasons makes it
    // possible: tier reach, a shared Create track graph, or a bridge that reaches both.
    //
    // Also lists the Create stations near this settlement's own frontages, because the
    // commonest reason a railway produces no route is that the station is further from the
    // caravan-station hut than `rail_station_range` — and nothing else would say so.
    private static int routes(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        SettlementData data = SettlementData.get(source.getServer());
        var config = com.thee.the_e.market.MarketData.config().caravans();

        java.util.List<String> stations = com.thee.the_e.rail.RailLinks.stationsFor(
                source.getServer(), data, settlement, config.railStationRange());
        source.sendSuccess(() -> Component.literal(settlement.name() + " rail: "
                + (stations.isEmpty()
                        ? "no Create station within " + config.railStationRange()
                                + " blocks of a caravan station hut"
                        : String.join("; ", stations))), false);

        var found = com.thee.the_e.caravan.CaravanService.reachableSettlements(
                source.getServer(), data, config, settlement);
        if (found.isEmpty()) {
            source.sendSuccess(() -> Component.literal(
                    "  no trade routes - nothing in reach, on its rail network, or bridgeable"), false);
            return 0;
        }
        for (var route : found) {
            // A bridged route says whether the toll applies, because that is the difference
            // between a route being worth taking and not — and a waived toll is otherwise
            // completely invisible.
            String why = route.direct()
                    ? (route.byRail() ? "BY RAIL"
                            : !route.byVessel().isEmpty() ? "BY " + route.byVessel().toUpperCase(Locale.ROOT)
                            : "in range")
                    : "via " + route.viaName() + (route.tollFree() ? " (toll-free, same nation)" : "");
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "  %-20s %7d blocks  %s", route.name(), route.distance(), why)), false);
        }
        return found.size();
    }

    // Binds a settlement to the colony covering its centre, creating that colony's station
    // ledger if it has none. The ledger is the settlement's store, so this is what makes a
    // settlement able to hold goods at all.
    //
    // NEEDS THE CENTRE'S CHUNK LOADED, because resolving a colony from a position reads the
    // world. That is why this is a command and not a background pass: an operator can stand
    // there, and a timer cannot. Everywhere else in the mod the binding is read back off the
    // ledger rather than resolved, for exactly the same reason.
    private static int bindColony(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        SettlementData data = SettlementData.get(source.getServer());

        com.thee.the_e.stock.StationLedger ledger = data.bindColony(source.getServer(), settlement);
        if (ledger == null) {
            source.sendFailure(Component.literal(
                    "No Minecolonies colony covers " + settlement.name() + " at "
                            + settlement.center().toShortString()
                            + " - either no colony claims it, or its chunk is not loaded"));
            return 0;
        }
        com.thee.the_e.stock.SettlementStock store = data.stock(settlement);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s bound to colony %d - store %d/%d, %d station(s)",
                settlement.name(), ledger.colonyId(), store.totalStored(), store.capacity(),
                ledger.stations().size())), true);
        return 1;
    }

    private static ServerLevel levelOf(CommandSourceStack source, Settlement settlement) throws CommandSyntaxException {
        ServerLevel level = source.getServer().getLevel(settlement.dimension());
        if (level == null) {
            throw ERROR_MISSING_DIMENSION.create(settlement.dimension().location());
        }
        return level;
    }

    private static int transfer(CommandContext<CommandSourceStack> context, boolean depositing)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Settlement settlement = resolve(context);
        Item item = ItemArgument.getItem(context, "item").getItem();
        int requested = IntegerArgumentType.getInteger(context, "count");
        // Start a spoilage clock the same way the trade and caravan paths do, or stock
        // placed by an operator would read as permanently fresh and never decay (§6.3d).
        final com.thee.the_e.stock.SettlementStock store =
                SettlementData.get(source.getServer()).stock(settlement);
        if (depositing) {
            store.markFreshIfEmpty(item, source.getServer().overworld().getGameTime());
        }
        int moved = depositing ? store.deposit(item, requested) : store.withdraw(item, requested);
        String verb = depositing ? "Deposited" : "Withdrew";

        if (moved == 0) {
            source.sendFailure(Component.literal(depositing
                    ? settlement.name() + " is full (" + store.totalStored() + "/"
                            + store.capacity() + ")"
                    : settlement.name() + " holds no " + BuiltInRegistries.ITEM.getKey(item)));
            return 0;
        }
        // Partial moves are the interesting case — deposit clamps to tier capacity and
        // withdraw clamps to stock, and callers are expected to handle the remainder.
        String suffix = moved < requested ? " (clamped from " + requested + ")" : "";
        source.sendSuccess(() -> Component.literal(
                verb + " " + moved + "x " + BuiltInRegistries.ITEM.getKey(item) + " "
                        + (depositing ? "into " : "from ") + settlement.name() + suffix
                        // ASCII only: the dedicated-server console is not reliably UTF-8.
                        + "; now " + store.totalStored() + "/" + store.capacity()), true);
        return moved;
    }

    private static String summarize(net.minecraft.server.MinecraftServer server, Settlement settlement) {
        com.thee.the_e.stock.SettlementStock store = SettlementData.get(server).stock(settlement);
        return settlement.name()
                + " [town hall " + com.thee.the_e.colony.ColonyLevel.key(server, settlement) + "]"
                + " " + store.totalStored() + "/" + store.capacity() + " stored"
                + ", owner " + settlement.owner().map(UUID::toString).orElse("<unowned>")
                + ", at " + settlement.center().toShortString()
                + " in " + settlement.dimension().location();
    }
}
