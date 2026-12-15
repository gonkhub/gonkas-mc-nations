package com.thee.the_e.mayor;

import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// THE PUPPET MAYOR (thee 1.72.0, gonkhub/gonkas-mc-nations#121). A colony that runs itself: a
// colony nobody owns always, an owned one when its owner switches it on. Designed in
// docs/PUPPET-MAYOR.md; the rulings it rests on are in its section 0.
//
// It never does Minecolonies' job. Builders, couriers, crafters and the request system do the
// work, exactly as for a player. The mayor only does what a player does with their hands: click
// "build/upgrade", place a hut, teach a recipe, start a research. And only ONE project at a
// time, counted from the colony's own work orders, the owner's included.
//
// WHEN IT THINKS: every THINK_TICKS (half a pass after the colony reconcile), for each colony it runs, and only while a real player has
// the colony loaded (ColonyIntegration.mayorPresent). Each think does at most one thing.
//
// NAMES NO MINECOLONIES TYPE; everything goes through ColonyIntegration.
public final class Mayor {

    public static final long THINK_TICKS = 200L;
    // A building that failed (the work order vanished without the level rising, or Minecolonies
    // refused the request) is left for a game day.
    public static final long COOL_DOWN_TICKS = 24000L;
    public static final long DEFAULT_BUDGET = 2500L;
    // A hut item asked for: the type steps aside this long so the rest of the list goes ahead.
    public static final long ITEM_WAIT_TICKS = 2400L;

    // The rig has no players; a scenario stands in for one here. Null in play.
    @Nullable
    private static Predicate<ColonyIntegration.ColonyRef> presenceOverride;

    private Mayor() {
    }

    public static void setPresenceOverride(@Nullable Predicate<ColonyIntegration.ColonyRef> override) {
        presenceOverride = override;
    }

    // Does the mayor run this colony? Always for one nobody owns; for an owned one, when the
    // owner switched it on.
    public static boolean runs(ColonyIntegration.ColonyRef ref, Settlement record) {
        return ColonyIntegration.isUnowned(ref) || (ColonyIntegration.ownerOf(ref) != null && record.mayor().enabled());
    }

    // The colony's temperament (#134): rolled once from its settlement id, then kept, unless the
    // owner chose one.
    public static Temperament temperament(Settlement record) {
        if (record.mayor().settleTemperament(record.id())) {
            record.markMayorDirty();
        }
        return record.mayor().temperament();
    }

    public static long budget(Settlement record) {
        final long set = record.mayor().budgetSetting();
        return set >= 0L ? set : DEFAULT_BUDGET;
    }

    public static void tick(MinecraftServer server) {
        if (!ColonyIntegration.isAvailable() || server.overworld().getGameTime() % THINK_TICKS != THINK_TICKS / 2L) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        for (ColonyIntegration.ColonyRef ref : ColonyIntegration.allColonies()) {
            final Settlement record = data.byId(SettlementData.idForColony(ref));
            if (record == null || !runs(ref, record) || !present(ref)) {
                continue;
            }
            try {
                think(server, ref, record);
            } catch (RuntimeException failed) {
                // One colony's surprise must not stop the others, or the server tick.
                theE.LOGGER.warn("[{}] the mayor of colony {} failed to think", theE.MODID, ref.id(), failed);
            }
        }
    }

    private static boolean present(ColonyIntegration.ColonyRef ref) {
        return presenceOverride != null ? presenceOverride.test(ref) : ColonyIntegration.mayorPresent(ref);
    }

    // One think: at most one world-changing action. Returns what it decided, for the log and tests.
    public static MayorPlan.Step think(MinecraftServer server, ColonyIntegration.ColonyRef ref, Settlement record) {
        final MayorState state = record.mayor();
        final long now = server.overworld().getGameTime();
        final MayorPlan.Census census = ColonyIntegration.mayorCensus(ref);
        if (census == null) {
            return new MayorPlan.Waiting("no town hall");
        }
        state.expire(now);
        settleStarted(ref, record, census, now);

        final MayorPlan.Step step = MayorPlan.next(census, key -> state.isBlocked(key, now), temperament(record));
        if (step instanceof MayorPlan.Busy || step instanceof MayorPlan.Waiting || step instanceof MayorPlan.Finished) {
            // Nothing to start: the think's one action, if any, is research, else teaching a
            // crafter. Neither is a "project": the one-project rule is about builds.
            String did = ColonyIntegration.mayorResearch(ref, MayorPlan.types());
            if (did == null) {
                did = teach(ref, record, census, now);
            }
            if (did != null) {
                theE.LOGGER.info("[{}] the mayor of colony {} {}", theE.MODID, ref.id(), did);
            }
            return step;
        }
        if (step instanceof MayorPlan.Upgrade upgrade) {
            if (ColonyIntegration.mayorRequestUpgrade(ref, upgrade.hut().pos())) {
                state.setStarted(new MayorState.Project(upgrade.hut().type(), upgrade.hut().pos(), upgrade.target(), now));
                theE.LOGGER.info("[{}] the mayor of colony {}: {}", theE.MODID, ref.id(), upgrade.describe());
            } else {
                state.block(MayorPlan.hutKey(upgrade.hut()), now + COOL_DOWN_TICKS);
                theE.LOGGER.info("[{}] the mayor of colony {} could not {}; trying it again in a day", theE.MODID,
                        ref.id(), upgrade.describe());
            }
            record.markMayorDirty();
        } else if (step instanceof MayorPlan.Build build) {
            return place(server, ref, record, census, build, now);
        }
        return step;
    }

    // A new hut: a site (MayorSites), its item in the Town Hall, then placed and asked to be built.
    // A site found but no item yet: the item is asked for and the type waits a little, so the next
    // lines go ahead meanwhile; it comes back to the top of the list when the item is there.
    private static MayorPlan.Step place(MinecraftServer server, ColonyIntegration.ColonyRef ref, Settlement record,
            MayorPlan.Census census, MayorPlan.Build build, long now) {
        final MayorState state = record.mayor();
        final String key = MayorPlan.buildKey(build.type());
        record.markMayorDirty();
        final java.util.List<MayorSites.Footprint> prints = ColonyIntegration.mayorFootprints(ref, build.type());
        if (prints == null) {
            state.block(key, now + COOL_DOWN_TICKS);
            return new MayorPlan.Waiting("no style has a blueprint for " + build.type());
        }
        final net.minecraft.server.level.ServerLevel level = server.getLevel(ref.dimension());
        final MayorSites.Site site = level == null ? null
                : MayorSites.find(level, census, prints, land(server, ref), MayorPlan.FISHERMAN.equals(build.type()));
        if (site == null) {
            state.block(key, now + COOL_DOWN_TICKS);
            theE.LOGGER.info("[{}] the mayor of colony {} found no site for a new {}; trying again in a day", theE.MODID,
                    ref.id(), build.type());
            return new MayorPlan.Waiting("no site for a new " + build.type());
        }
        if (!ColonyIntegration.mayorHutItemReady(ref, build.type())) {
            state.block(key, now + ITEM_WAIT_TICKS);
            return new MayorPlan.Waiting("the hut item for a new " + build.type() + " is asked for");
        }
        final String refused = ColonyIntegration.mayorPlace(ref, build.type(), site.hut(), site.rotation());
        if (refused != null) {
            state.block(key, now + COOL_DOWN_TICKS);
            theE.LOGGER.info("[{}] the mayor of colony {} could not place a new {}: {}", theE.MODID, ref.id(),
                    build.type(), refused);
            return new MayorPlan.Waiting(refused);
        }
        state.setStarted(new MayorState.Project(build.type(), site.hut(), 1, now));
        theE.LOGGER.info("[{}] the mayor of colony {} placed a new {} at {}", theE.MODID, ref.id(), build.type(),
                site.hut().toShortString());
        return build;
    }

    // ---- teaching crafters (docs/PUPPET-MAYOR.md 7) -------------------------------------------
    //
    // The user, 2026-12-13: "an automatic colony, if it makes a sawmill, should automatically be
    // able to make wooden tools there and iron at a blacksmith and such." Minecolonies' Sawmill
    // knows no recipes of its own and its Blacksmith does not know iron tools, so the mayor
    // teaches them, as a player would: first each crafter's seed list (what its citizens and
    // guards keep asking for), then whatever the colony's open requests are waiting on that one
    // of its crafters could learn. One recipe a think. Never one the owner took away.

    public static final java.util.Map<String, java.util.List<String>> SEEDS = java.util.Map.of(
            "minecolonies:sawmill", java.util.List.of("minecraft:wooden_pickaxe", "minecraft:wooden_axe",
                    "minecraft:wooden_shovel", "minecraft:wooden_hoe", "minecraft:wooden_sword", "minecraft:stick",
                    "minecraft:chest", "minecraft:crafting_table"),
            "minecolonies:blacksmith", java.util.List.of("minecraft:iron_pickaxe", "minecraft:iron_axe",
                    "minecraft:iron_shovel", "minecraft:iron_hoe", "minecraft:iron_sword", "minecraft:shears",
                    "minecraft:iron_helmet", "minecraft:iron_chestplate", "minecraft:iron_leggings",
                    "minecraft:iron_boots"),
            "minecolonies:stonemason", java.util.List.of("minecraft:stone_bricks", "minecraft:furnace"));

    // Crafters the colony's open requests may be taught to.
    private static final java.util.List<String> CRAFTERS = java.util.List.of("minecolonies:sawmill",
            "minecolonies:blacksmith", "minecolonies:stonemason", "minecolonies:fletcher", "minecolonies:mechanic");
    // Open requests looked at per think.
    private static final int WANTS_PER_THINK = 8;

    // hut|item pairs a crafter would not take, and when to ask again. Not saved: a restart only
    // means asking once more.
    private static final java.util.Map<String, Long> REFUSED = new java.util.HashMap<>();

    // Teaches one recipe, or none. Says what it did, or null.
    @Nullable
    static String teach(ColonyIntegration.ColonyRef ref, Settlement record, MayorPlan.Census census, long now) {
        final java.util.List<MayorPlan.Hut> crafters = census.huts().stream()
                .filter(hut -> hut.level() >= 1 && CRAFTERS.contains(hut.type())).toList();
        if (crafters.isEmpty()) {
            return null;
        }
        for (MayorPlan.Hut hut : crafters) {
            for (String id : SEEDS.getOrDefault(hut.type(), java.util.List.of())) {
                final String done = teachOne(ref, record, hut, id, now);
                if (done != null) {
                    return done;
                }
            }
        }
        int looked = 0;
        for (ColonyIntegration.Want want : ColonyIntegration.openWants(ref, java.util.Set.of())) {
            if (looked++ >= WANTS_PER_THINK) {
                break;
            }
            final String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(want.item()).toString();
            if (crafters.stream().anyMatch(hut -> ColonyIntegration.mayorKnows(ref, hut.pos(), want.item()))) {
                continue;
            }
            for (MayorPlan.Hut hut : crafters) {
                final String done = teachOne(ref, record, hut, id, now);
                if (done != null) {
                    return done;
                }
            }
        }
        return null;
    }

    @Nullable
    private static String teachOne(ColonyIntegration.ColonyRef ref, Settlement record, MayorPlan.Hut hut, String id,
            long now) {
        final MayorState state = record.mayor();
        final String key = MayorPlan.hutKey(hut);
        final net.minecraft.world.item.Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM
                .getOptional(net.minecraft.resources.ResourceLocation.tryParse(id)).orElse(null);
        // Taught before: still held, or the owner took it away. Either way, not again.
        if (item == null || state.hasTaught(key, id)) {
            return null;
        }
        final String refusedKey = key + "|" + id;
        final Long until = REFUSED.get(refusedKey);
        if (until != null && until > now) {
            return null;
        }
        final String result = ColonyIntegration.mayorTeach(ref, hut.pos(), item);
        if ("TAUGHT".equals(result)) {
            state.recordTaught(key, id);
            record.markMayorDirty();
            return "taught the " + hut.type() + " at " + hut.pos().toShortString() + " to make " + id;
        }
        if ("CANNOT".equals(result)) {
            REFUSED.put(refusedKey, now + COOL_DOWN_TICKS);
        }
        return null;
    }

    // The colony's own claimed chunks, and the outposts it keeps its distance from.
    public static MayorSites.Land land(MinecraftServer server, ColonyIntegration.ColonyRef ref) {
        final int spacing = Math.max(0, com.thee.the_e.market.MarketData.config().claims().outpostSpacingBlocks());
        return new MayorSites.Land() {
            @Override
            public boolean ours(int chunkX, int chunkZ) {
                return ColonyIntegration.owningColony(ref.dimension(),
                        new net.minecraft.world.level.ChunkPos(chunkX, chunkZ)) == ref.id();
            }

            @Override
            public boolean outpostNear(net.minecraft.core.BlockPos pos) {
                // The hut claims a chunk round itself, so a chunk's width more.
                return com.thee.the_e.outpost.Outposts.within(server, ref.dimension(), pos, spacing + 32) != null;
            }
        };
    }

    // The last project the mayor asked for: finished, still going, or gone without finishing.
    private static void settleStarted(ColonyIntegration.ColonyRef ref, Settlement record, MayorPlan.Census census,
            long now) {
        final MayorState state = record.mayor();
        final MayorState.Project started = state.started();
        if (started == null || census.project() != null) {
            return;
        }
        final int level = ColonyIntegration.buildingLevelAt(ref, started.pos());
        if (level < started.target()) {
            // Cancelled by the owner, or the building is gone: leave it for a day.
            state.block(started.type() + "@" + started.pos().toShortString(), now + COOL_DOWN_TICKS);
            theE.LOGGER.info("[{}] the mayor of colony {}: {} at {} stopped short of level {}", theE.MODID, ref.id(),
                    started.type(), started.pos().toShortString(), started.target());
        }
        state.setStarted(null);
        record.markMayorDirty();
    }

    // ---- commands -----------------------------------------------------------------------------
    //
    // /mayor puppet on|off, /mayor budget <spurs>, /mayor status. Standing in the colony. Switching
    // and the budget are the OWNER's alone: officers could otherwise spend the bank.

    public static void register(final RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("mayor")
                .then(Commands.literal("puppet")
                        .then(Commands.literal("on").executes(context -> puppet(context, true)))
                        .then(Commands.literal("off").executes(context -> puppet(context, false))))
                .then(Commands.literal("budget")
                        .then(Commands.argument("spurs", LongArgumentType.longArg(0L))
                                .executes(context -> budget(context, LongArgumentType.getLong(context, "spurs")))))
                .then(Commands.literal("temperament")
                        .then(Commands.argument("kind", StringArgumentType.word())
                                .suggests((context, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(
                                        java.util.Arrays.stream(Temperament.values()).map(Temperament::id), builder))
                                .executes(context -> temperament(context, StringArgumentType.getString(context, "kind")))))
                .then(Commands.literal("status").executes(Mayor::status)));
    }

    public enum Change {
        OK,
        NOT_IN_A_COLONY,
        // A colony nobody owns always runs itself; there is nobody to switch it.
        NO_OWNER,
        NOT_THE_OWNER
    }

    public static Change setPuppet(MinecraftServer server, ServerPlayer player,
            @Nullable ColonyIntegration.ColonyRef ref, boolean on) {
        final Settlement record = ownersRecord(server, player, ref);
        final Change refused = refusal(player, ref, record);
        if (refused != null) {
            return refused;
        }
        record.mayor().setEnabled(on);
        record.markMayorDirty();
        return Change.OK;
    }

    public static Change setBudget(MinecraftServer server, ServerPlayer player,
            @Nullable ColonyIntegration.ColonyRef ref, long spurs) {
        final Settlement record = ownersRecord(server, player, ref);
        final Change refused = refusal(player, ref, record);
        if (refused != null) {
            return refused;
        }
        record.mayor().setBudget(spurs);
        record.markMayorDirty();
        return Change.OK;
    }

    // The owner chooses what the mayor puts first (#134). Allowed whether or not the mayor is on
    // yet, so it can be set before switching on; a colony nobody owns keeps its roll.
    public static Change setTemperament(MinecraftServer server, ServerPlayer player,
            @Nullable ColonyIntegration.ColonyRef ref, Temperament chosen) {
        final Settlement record = ownersRecord(server, player, ref);
        final Change refused = refusal(player, ref, record);
        if (refused != null) {
            return refused;
        }
        record.mayor().setTemperament(chosen);
        record.markMayorDirty();
        return Change.OK;
    }

    @Nullable
    private static Settlement ownersRecord(MinecraftServer server, ServerPlayer player,
            @Nullable ColonyIntegration.ColonyRef ref) {
        return ref == null ? null : SettlementData.get(server).byId(SettlementData.idForColony(ref));
    }

    @Nullable
    private static Change refusal(ServerPlayer player, @Nullable ColonyIntegration.ColonyRef ref,
            @Nullable Settlement record) {
        if (ref == null || record == null) {
            return Change.NOT_IN_A_COLONY;
        }
        if (ColonyIntegration.isUnowned(ref)) {
            return Change.NO_OWNER;
        }
        if (!player.getUUID().equals(ColonyIntegration.ownerOf(ref))) {
            return Change.NOT_THE_OWNER;
        }
        return null;
    }

    @Nullable
    private static ColonyIntegration.ColonyRef here(CommandSourceStack source, ServerPlayer player) {
        return ColonyIntegration.colonyAt(source.getServer(), player.serverLevel().dimension(), player.blockPosition());
    }

    private static int puppet(CommandContext<CommandSourceStack> context, boolean on) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final Change change = setPuppet(source.getServer(), player, here(source, player), on);
        if (change == Change.OK) {
            source.sendSuccess(() -> Component.literal(on
                    ? "The colony runs itself now, one project at a time, within its daily budget"
                    : "You run the colony yourself again"), false);
            return 1;
        }
        source.sendFailure(Component.literal(explain(change)));
        return 0;
    }

    private static int budget(CommandContext<CommandSourceStack> context, long spurs) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final Change change = setBudget(source.getServer(), player, here(source, player), spurs);
        if (change == Change.OK) {
            source.sendSuccess(() -> Component.literal("The mayor may spend " + spurs + " spurs a day"), false);
            return 1;
        }
        source.sendFailure(Component.literal(explain(change)));
        return 0;
    }

    private static int temperament(CommandContext<CommandSourceStack> context, String kind)
            throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final Temperament chosen = Temperament.byId(kind);
        if (chosen == null) {
            source.sendFailure(Component.literal("No such temperament. Pick one of: builder, trader, fisher, "
                    + "farmer, scholar"));
            return 0;
        }
        final Change change = setTemperament(source.getServer(), player, here(source, player), chosen);
        if (change == Change.OK) {
            source.sendSuccess(() -> Component.literal("Temperament: " + chosen.describe()), false);
            return 1;
        }
        source.sendFailure(Component.literal(explain(change)));
        return 0;
    }

    private static int status(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final ColonyIntegration.ColonyRef ref = here(source, player);
        final Settlement record = ownersRecord(source.getServer(), player, ref);
        if (ref == null || record == null) {
            source.sendFailure(Component.literal(explain(Change.NOT_IN_A_COLONY)));
            return 0;
        }
        final boolean runs = runs(ref, record);
        final long day = source.getServer().overworld().getGameTime() / 24000L;
        final MayorPlan.Census census = ColonyIntegration.mayorCensus(ref);
        final String next = census == null ? "no town hall"
                : MayorPlan.next(census, key -> record.mayor().isBlocked(key, source.getServer().overworld().getGameTime()),
                        temperament(record)).describe();
        source.sendSuccess(() -> Component.literal((runs ? "Puppet mayor: on" : "Puppet mayor: off")
                + ". Temperament: " + temperament(record).describe() + " Budget " + budget(record) + " spurs a day, " + record.mayor().spentOn(day) + " spent today. "
                + (runs ? "Next: " + next : "")), false);
        return 1;
    }

    public static String explain(Change change) {
        return switch (change) {
            case NOT_IN_A_COLONY -> "Stand inside your colony";
            case NO_OWNER -> "This colony has no mayor, so it runs itself. Volunteer to run it";
            case NOT_THE_OWNER -> "Only the colony's owner can change its mayor";
            default -> "";
        };
    }
}
