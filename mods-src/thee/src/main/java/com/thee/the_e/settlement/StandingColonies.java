package com.thee.the_e.settlement;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// STANDING COLONIES (thee 1.72.0, gonkhub/gonkas-mc-nations#121): colonies with no mayor, that a
// player takes over by volunteering.
//
// The user's goal, 2026-12-12: "pre-existing colonies ... someone can commandeer them and take
// them over, volunteering as their mayor. Then it becomes their colony." And the rulings that
// followed: taking one over is FREE, and there is NO LIMIT to how many a player may take.
//
// Two halves. WAKING, at the bottom of this file, is where they come from: a village Minecolonies
// generated is made a colony with no mayor when a player first comes near it. THE TAKE-OVER is
// the rest. A colony with no mayor is Minecolonies' own "abandoned" colony
// (ColonyBridge.isUnowned), however it came to be one: generated that way, or left that way by an
// operator's /minecolonies colony setAbandoned. Standing inside it, `/mayor volunteer` makes the
// player its owner in Minecolonies, and so everywhere else: its record, its bank, its station.
//
// NOTHING IS PAID AND NOTHING IS COUNTED, by the ruling. The one founding grant a player ever
// gets (#108) is not a price for this: an unowned colony is paid none (ColonyBridge.ownerOf says
// nobody owns it), and its first mayor's grant goes to it like any first colony's would.
//
// NAMES NO MINECOLONIES TYPE; everything goes through ColonyIntegration.
public final class StandingColonies {

    public enum Result {
        OK,
        // The player is not standing in a colony.
        NOT_IN_A_COLONY,
        // The colony has an owner already. Only one with none can be taken.
        HAS_A_MAYOR,
        // Minecolonies refused the change of owner.
        FAILED
    }

    private StandingColonies() {
    }

    public static void register(final RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("mayor")
                .then(Commands.literal("volunteer").executes(StandingColonies::volunteer)));
    }

    private static int volunteer(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(source.getServer(),
                player.serverLevel().dimension(), player.blockPosition());
        final Result result = volunteer(source.getServer(), player, ref);
        switch (result) {
            case OK -> source.sendSuccess(() -> Component.literal("You are the mayor of "
                    + nameOf(source.getServer(), ref) + ". It is your colony now."), false);
            case NOT_IN_A_COLONY -> source.sendFailure(Component.literal(
                    "Stand inside a colony that has no mayor to volunteer as its mayor"));
            case HAS_A_MAYOR -> source.sendFailure(Component.literal(nameOf(source.getServer(), ref)
                    + " already has a mayor"));
            default -> source.sendFailure(Component.literal("The colony would not take a new mayor"));
        }
        return result == Result.OK ? 1 : 0;
    }

    private static String nameOf(MinecraftServer server, ColonyIntegration.ColonyRef ref) {
        final String name = ref == null ? null : ColonyIntegration.nameOf(server, ref);
        return name == null ? "this colony" : name;
    }

    // `player` becomes the owner of the unowned colony `ref`. Free, and whatever else they own.
    public static Result volunteer(MinecraftServer server, ServerPlayer player,
            @org.jetbrains.annotations.Nullable ColonyIntegration.ColonyRef ref) {
        if (ref == null) {
            return Result.NOT_IN_A_COLONY;
        }
        if (!ColonyIntegration.isUnowned(ref)) {
            return Result.HAS_A_MAYOR;
        }
        if (!ColonyIntegration.takeOver(ref, player)) {
            return Result.FAILED;
        }
        // The record follows now rather than at the next pass over the colonies, so the new
        // mayor's station, bank and founding grant are theirs from this tick.
        final SettlementData data = SettlementData.get(server);
        final StationLedger ledger = data.ledgerForColony(ref.id(), ref.dimension());
        final Settlement record = ledger == null ? data.byId(SettlementData.idForColony(ref))
                : ledger.settlementId().map(data::byId).orElse(data.byId(SettlementData.idForColony(ref)));
        if (record != null) {
            record.setOwner(player.getUUID());
            // The puppet mayor goes off and the volunteer is the mayor (ruled 2026-12-13, Q10).
            // They may switch it back on from the Town Hall.
            record.mayor().handOver();
            data.setDirty();
        }
        com.thee.the_e.goals.TradeGoals.earn(server, player.getUUID(), com.thee.the_e.goals.TradeGoals.MAYOR);
        theE.LOGGER.info("[{}] {} volunteered as mayor of {} (colony {})", theE.MODID,
                player.getGameProfile().getName(), nameOf(server, ref), ref.id());
        return Result.OK;
    }

    // ---- telling a player ----------------------------------------------------------------
    //
    // Nothing else in the game says that a colony with no mayor can be taken over. A player is
    // told once for each such colony, the first time they stand inside it, and never again: the
    // note of it is kept with the player (Player.PERSISTED_NBT_TAG, which survives death).
    // Clicking the line only writes the command in their chat box; sending it is theirs to do.

    private static final String TOLD_KEY = "thee_told_no_mayor";

    public static void tellVisitors(final MinecraftServer server) {
        if (!ColonyIntegration.isAvailable()) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.isSpectator()) {
                final Component line = visitorLine(server, player, ColonyIntegration.colonyAt(server,
                        player.serverLevel().dimension(), player.blockPosition()));
                if (line != null) {
                    player.sendSystemMessage(line);
                }
            }
        }
    }

    // What to tell `player`, who is standing in `ref`, or null for nothing: the colony has a
    // mayor, or they have been told of this one. Asking counts as telling.
    @org.jetbrains.annotations.Nullable
    public static Component visitorLine(final MinecraftServer server, final ServerPlayer player,
            @org.jetbrains.annotations.Nullable final ColonyIntegration.ColonyRef ref) {
        if (!ColonyIntegration.isUnowned(ref)) {
            return null;
        }
        final net.minecraft.nbt.CompoundTag all = player.getPersistentData();
        final net.minecraft.nbt.CompoundTag kept = all.getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG);
        final net.minecraft.nbt.CompoundTag told = kept.getCompound(TOLD_KEY);
        final String colony = SettlementData.idForColony(ref).toString();
        if (told.contains(colony)) {
            return null;
        }
        told.putBoolean(colony, true);
        kept.put(TOLD_KEY, told);
        all.put(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG, kept);
        final String command = "/mayor volunteer";
        return Component.literal(nameOf(server, ref) + " has no mayor. To make it your colony, for free, use ")
                .append(Component.literal(command).withStyle(style -> style
                        .withColor(net.minecraft.ChatFormatting.GREEN).withUnderlined(true)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent(
                                net.minecraft.network.chat.ClickEvent.Action.SUGGEST_COMMAND, command))));
    }

    // ---- waking --------------------------------------------------------------------------
    //
    // WHERE STANDING COLONIES COME FROM. Minecolonies generates ready-built villages and leaves
    // them asleep: huts with no colony, until a player claims the town hall (and it refuses a
    // player who already has a colony). The user's ruling, 2026-12-12, is that a standing colony
    // is "alive" before anyone takes it. So the first time a player comes near one, it is made a
    // real colony with no mayor, every hut in it a building at the level it was generated at.
    // Its citizens then live and work whenever somebody is there, and anybody may `/mayor
    // volunteer` for it. How it is done on Minecolonies' side is colony/VillageBridge.
    //
    // WHAT STARTS IT: a chunk loading with a sleeping hut in it, and then a player within
    // `claims.wake_range` blocks of the town hall. Not the chunk load alone - a forced chunk, a
    // train or a pre-generation run loads land nobody is looking at, and a colony does nothing
    // without a player in it anyway. The load event only notes where the huts are (it must stay
    // cheap, and making a colony from inside a chunk load is asking for trouble); a pass once a
    // second does the rest.
    //
    // WHAT IT IS CALLED: a made-up place name, the same one every time for the same town hall.
    // Minecolonies' own names for these villages are client language files and cannot be read
    // here. A mayor renames their colony in the Town Hall like any other.
    //
    // A VILLAGE MINECOLONIES' OWN CLAIM REACHES FIRST (which needs waking switched off, since a
    // player has to walk up to it to claim it) is that player's colony by Minecolonies' rules,
    // and is left alone: only a colony with no mayor has huts joined to it. Its other huts stay
    // asleep until its owner right-clicks each, as Minecolonies has it.

    // How far from its town hall a village's own huts can be. Minecolonies builds one inside 80
    // blocks of its middle, which is the town hall's piece; 112 leaves room for that piece's own
    // size. Villages are placed hundreds of blocks apart, so this never reaches a second one.
    private static final int VILLAGE_REACH = 112;

    private static final long PASS_TICKS = 20L;

    // Sleeping huts in chunks that are loaded, by dimension, in the order they were seen. Not
    // saved: the huts say what they are, and are seen again every time their chunk loads.
    private static final java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
            java.util.Set<net.minecraft.core.BlockPos>> SEEN = new java.util.HashMap<>();
    // Town halls that would not wake, so the reason is logged once and not every second. They
    // are still asked again each pass.
    private static final java.util.Set<net.minecraft.core.BlockPos> REFUSED = new java.util.HashSet<>();

    public static void onChunkLoad(final net.neoforged.neoforge.event.level.ChunkEvent.Load event) {
        if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel level
                && event.getChunk() instanceof net.minecraft.world.level.chunk.LevelChunk chunk) {
            notice(level, chunk);
        }
    }

    // Notes the sleeping huts in a loaded chunk, for the next pass. Returns how many.
    public static int notice(net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.chunk.LevelChunk chunk) {
        final java.util.List<net.minecraft.core.BlockPos> huts = ColonyIntegration.taggedHuts(chunk);
        if (!huts.isEmpty()) {
            SEEN.computeIfAbsent(level.dimension(), key -> new java.util.LinkedHashSet<>()).addAll(huts);
        }
        return huts.size();
    }

    public static void tick(final MinecraftServer server) {
        if (server.overworld().getGameTime() % PASS_TICKS != 0L) {
            return;
        }
        tellVisitors(server);
        if (SEEN.isEmpty()) {
            return;
        }
        if (!com.thee.the_e.market.MarketData.config().claims().wakeVillages()) {
            // Switched off: nothing is kept either, or the list would only ever grow.
            clear();
            return;
        }
        final int range = Math.max(0, com.thee.the_e.market.MarketData.config().claims().wakeRange());
        pass(server, (level, pos) -> someoneNear(level, pos, range));
    }

    // Is a player who is really there within `range` blocks of `pos`, on the ground? A spectator
    // is not there, and a FakePlayer is never in the list.
    private static boolean someoneNear(net.minecraft.server.level.ServerLevel level,
            net.minecraft.core.BlockPos pos, int range) {
        final double limit = (double) range * range;
        for (ServerPlayer player : level.players()) {
            final double dx = player.getX() - (pos.getX() + 0.5D);
            final double dz = player.getZ() - (pos.getZ() + 0.5D);
            if (!player.isSpectator() && dx * dx + dz * dz <= limit) {
                return true;
            }
        }
        return false;
    }

    // One pass over the huts that have been seen: wakes every sleeping town hall `near` says a
    // player is by, then joins every other sleeping hut to the mayorless colony it belongs to.
    // Returns how many huts became buildings. `near` is a parameter so the test rig, which has
    // no players, can stand in for one.
    public static int pass(final MinecraftServer server, final java.util.function.BiPredicate<
            net.minecraft.server.level.ServerLevel, net.minecraft.core.BlockPos> near) {
        int woken = 0;
        boolean founded = false;
        for (var entry : SEEN.entrySet()) {
            final net.minecraft.server.level.ServerLevel level = server.getLevel(entry.getKey());
            final java.util.Set<net.minecraft.core.BlockPos> seen = entry.getValue();
            if (level == null) {
                seen.clear();
                continue;
            }
            // Town halls first, so a village's huts find their colony in the same pass.
            final java.util.List<net.minecraft.core.BlockPos> huts = new java.util.ArrayList<>();
            for (final var each = seen.iterator(); each.hasNext();) {
                final net.minecraft.core.BlockPos pos = each.next();
                // Gone with its chunk. It is seen again when the chunk next loads.
                if (!level.isLoaded(pos)) {
                    each.remove();
                    continue;
                }
                final ColonyIntegration.Dormant what = ColonyIntegration.dormant(level, pos);
                if (what == ColonyIntegration.Dormant.NO) {
                    each.remove();
                } else if (what == ColonyIntegration.Dormant.HUT) {
                    huts.add(pos);
                } else if (near.test(level, pos) && wake(server, level, pos) != null) {
                    // One that would not wake stays on the list and is asked again: what kept
                    // it asleep (an outpost, a neighbour) may go.
                    each.remove();
                    woken++;
                    founded = true;
                }
            }
            for (net.minecraft.core.BlockPos pos : huts) {
                final ColonyIntegration.ColonyRef ref = ColonyIntegration.standingColonyFor(level, pos, VILLAGE_REACH);
                // No colony for it yet: its town hall has not woken. It waits its turn.
                if (ref == null) {
                    continue;
                }
                seen.remove(pos);
                if (ColonyIntegration.joinHut(level, pos, ref)) {
                    woken++;
                } else {
                    theE.LOGGER.warn("[{}] the hut at {} would not join colony {}", theE.MODID,
                            pos.toShortString(), ref.id());
                }
            }
        }
        SEEN.values().removeIf(java.util.Set::isEmpty);
        if (founded) {
            // The record follows now, as it does on a take-over: the colony is on the map and on
            // the trade network from this tick, owned by nobody.
            SettlementData.get(server).reconcileColonies(server);
        }
        return woken;
    }

    // Makes the sleeping town hall at `pos` a colony with no mayor. Null when it would not.
    @org.jetbrains.annotations.Nullable
    private static ColonyIntegration.ColonyRef wake(MinecraftServer server,
            net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos) {
        // THE SPACING RULE HOLDS HERE TOO. A colony may not be founded with its borders inside
        // `claims.outpost_spacing_blocks` of another colony's or of an outpost (ruled for
        // outposts and "passed to colonies"; mixin/ColonySpacingMixin refuses a player at the
        // same line). A village that near stays asleep, and a player is refused it as well.
        // Whether standing colonies should be let off the rule is not ruled.
        final String tooNear = com.thee.the_e.outpost.Outposts.refuseColony(server, level.dimension(), pos);
        if (tooNear != null) {
            if (REFUSED.add(pos)) {
                theE.LOGGER.info("[{}] the village at {} was left asleep. {}", theE.MODID, pos.toShortString(), tooNear);
            }
            return null;
        }
        final String name = nameFor(server, pos);
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.wakeVillage(level, pos, name,
                net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level));
        if (ref == null) {
            if (REFUSED.add(pos)) {
                theE.LOGGER.info("[{}] the village at {} was left asleep: another colony holds the ground or is"
                        + " too near, or its style is not on this server", theE.MODID, pos.toShortString());
            }
            return null;
        }
        REFUSED.remove(pos);
        theE.LOGGER.info("[{}] the village at {} woke as {} (colony {}), with no mayor", theE.MODID,
                pos.toShortString(), name, ref.id());
        return ref;
    }

    private static final String[] NAME_HEADS = {"Alder", "Ash", "Black", "Bram", "Cold", "Dun", "Elm", "Fair",
            "Fen", "Glen", "Grey", "Har", "High", "Lang", "Mar", "Mill", "Nor", "Oak", "Red", "Stan", "Thorn",
            "Wes", "Whit", "Wind"};
    private static final String[] NAME_TAILS = {"bury", "by", "combe", "dale", "field", "ford", "ham", "hollow",
            "mere", "moor", "stead", "thorpe", "ton", "wick", "wood", "worth"};

    // A place name for the village whose town hall is at `pos`: the same one each time for the
    // same spot, and never one a colony already has.
    static String nameFor(MinecraftServer server, net.minecraft.core.BlockPos pos) {
        final java.util.Set<String> taken = new java.util.HashSet<>();
        for (ColonyIntegration.ColonyRef ref : ColonyIntegration.allColonies()) {
            final String name = ColonyIntegration.nameOf(server, ref);
            if (name != null) {
                taken.add(name);
            }
        }
        final java.util.Random random = new java.util.Random(pos.asLong());
        final int names = NAME_HEADS.length * NAME_TAILS.length;
        final int first = random.nextInt(names);
        for (int step = 0; step < names; step++) {
            final int at = (first + step) % names;
            final String name = NAME_HEADS[at / NAME_TAILS.length] + NAME_TAILS[at % NAME_TAILS.length];
            if (!taken.contains(name)) {
                return name;
            }
        }
        return NAME_HEADS[first / NAME_TAILS.length] + NAME_TAILS[first % NAME_TAILS.length] + " " + (taken.size() + 1);
    }

    // The huts seen belong to one world; nothing of them survives into the next.
    public static void clear() {
        SEEN.clear();
        REFUSED.clear();
    }
}
