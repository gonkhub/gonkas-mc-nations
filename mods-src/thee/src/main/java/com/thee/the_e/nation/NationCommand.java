package com.thee.the_e.nation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// /nation — the whole politics layer.
//
// THE MEMBERSHIP REWORK (2026-11-22). This tree used to be built around VASSALAGE: two
// nations, one agreeing to answer to the other, under `/nation vassal invite|petition|accept`.
// Every argument in that subtree was resolved as a NATION, which is why inviting a colony
// failed with "no nation called <colony>" — and the shim that tried to paper over it quietly
// chartered the colony as a nation of one before vassalising it. The user's model is one
// level: a player founds a nation and INVITES COLONIES into it. So:
//
//   /nation invite  <nation> <colony>    the founder invites a colony
//   /nation join    <colony> <nation>    a colony's owner asks to join
//   /nation accept  <nation> <colony>    whoever was asked says yes
//   /nation reject  <nation> <colony>    either side says no, or withdraws
//   /nation invites                      what is pending for you
//   /nation leave   <colony>             a member colony walks out, any time, free
//   /nation release <nation> <colony>    the founder lets a colony go
//
// ARGUMENT ORDER IS ALWAYS NATION THEN COLONY on the commands both sides use (accept, reject),
// so nobody has to remember which side they are on to type it. `join` reads the other way
// because it is said from the colony's side, and tab completion offers the right names in
// every slot.
//
// PERMISSION MODEL. `/nation settlement ...` stays operator-only: it is the admin surface.
// Everything else is for players, gated by WHO THEY ARE to the thing named — a nation's
// founder acts for the nation, a colony's Minecolonies owner acts for the colony — and an
// operator may act for either. Reading (`list`, `info`) is open to everyone.
//
// `dissolve` is open to the founder now. It used to be operator-only because it freed a whole
// tree of vassal nations; it now only releases colonies back to independence, and a capital
// that wants to join somebody else's nation has to be able to do it (see Nation: a seat
// dissolves first rather than nesting).
public final class NationCommand {

    private NationCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher(), event.getBuildContext());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher,
            net.minecraft.commands.CommandBuildContext buildContext) {
        dispatcher.register(Commands.literal("nation")
                // ONE TREE. The operator half used to be a separate `/settlement`
                // root; it hangs here now, keeping its own permission gate.
                .then(com.thee.the_e.settlement.SettlementCommand.node(buildContext))
                .then(Commands.literal("list").executes(NationCommand::list))
                .then(Commands.literal("info")
                        .then(nationName(SUGGEST_NATIONS).executes(NationCommand::info)))
                // Readiness without founding, so a player can see what they still have to
                // grow instead of discovering it one refusal at a time.
                .then(Commands.literal("check")
                        .then(colonyName(SUGGEST_SETTLEMENTS).executes(NationCommand::check)))
                .then(Commands.literal("found")
                        .then(colonyName(SUGGEST_FREE_COLONIES)
                                .then(Commands.argument("nation", StringArgumentType.string())
                                        .executes(NationCommand::found))))
                // ---- membership ----
                .then(Commands.literal("invite")
                        .then(nationName(SUGGEST_NATIONS)
                                .then(colonyName(SUGGEST_FREE_COLONIES)
                                        .executes(NationCommand::invite))))
                .then(Commands.literal("join")
                        .then(colonyName(SUGGEST_FREE_COLONIES)
                                .then(nationName(SUGGEST_NATIONS)
                                        .executes(NationCommand::join))))
                .then(Commands.literal("accept")
                        .then(nationName(SUGGEST_PENDING_NATIONS)
                                .then(colonyName(SUGGEST_PENDING_COLONIES)
                                        .executes(NationCommand::accept))))
                .then(Commands.literal("reject")
                        .then(nationName(SUGGEST_PENDING_NATIONS)
                                .then(colonyName(SUGGEST_PENDING_COLONIES)
                                        .executes(NationCommand::reject))))
                .then(Commands.literal("invites").executes(NationCommand::invites))
                .then(Commands.literal("leave")
                        .then(colonyName(SUGGEST_MEMBER_COLONIES)
                                .executes(NationCommand::leave)))
                .then(Commands.literal("release")
                        .then(nationName(SUGGEST_NATIONS)
                                .then(colonyName(SUGGEST_MEMBERS_OF_NATION)
                                        .executes(NationCommand::release))))
                // WHAT A NATION SELLS ITS COLONIES. A member colony pays its nation for
                // soldiers or for a research another member already has.
                .then(Commands.literal("lease")
                        .then(Commands.literal("defence")
                                .then(colonyName(SUGGEST_MEMBER_COLONIES)
                                        .executes(ctx -> lease(ctx, Service.DEFENCE))))
                        .then(Commands.literal("research")
                                .then(colonyName(SUGGEST_MEMBER_COLONIES)
                                        .executes(ctx -> lease(ctx, Service.RESEARCH)))))
                .then(Commands.literal("dissolve")
                        .then(nationName(SUGGEST_NATIONS).executes(NationCommand::dissolve)))
                // ---- territory: the hand-drawn blob on Xaero's world map ----
                .then(Commands.literal("border")
                        .then(Commands.literal("draw")
                                .then(nationName(SUGGEST_NATIONS).executes(NationCommand::borderDraw)))
                        .then(Commands.literal("clear")
                                .then(nationName(SUGGEST_NATIONS).executes(NationCommand::borderClear)))));
    }

    // TAB COMPLETION ON EVERY NAME ARGUMENT, narrowed to the names that can actually work in
    // that slot. Nations and colonies are named in free text by whoever founded them, and a
    // suggestion list that offers a colony which is already taken teaches the player nothing
    // except that the command refuses.
    //
    // Built from live data on each request rather than cached: a stale list would offer a
    // colony that joined somebody a minute ago.
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_NATIONS = (ctx, builder) -> {
        final List<String> names = new ArrayList<>();
        for (Nation nation : SettlementData.get(ctx.getSource().getServer()).nations()) {
            names.add(nation.name());
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_SETTLEMENTS = (ctx, builder) -> {
        final List<String> names = new ArrayList<>();
        for (Settlement settlement : SettlementData.get(ctx.getSource().getServer()).all()) {
            names.add(settlement.name());
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    // Colonies in no nation: the only ones that can be invited, can ask to join, or can found.
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_FREE_COLONIES = (ctx, builder) -> {
        final SettlementData data = SettlementData.get(ctx.getSource().getServer());
        final List<String> names = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            if (NationService.holding(data.nations(), settlement.id()) == null) {
                names.add(settlement.name());
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    // Colonies in some nation, for `leave` and `lease`.
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_MEMBER_COLONIES = (ctx, builder) -> {
        final SettlementData data = SettlementData.get(ctx.getSource().getServer());
        final List<String> names = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            if (NationService.holding(data.nations(), settlement.id()) != null) {
                names.add(settlement.name());
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    // The non-capital members of the nation already typed in the `name` slot, for `release`.
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_MEMBERS_OF_NATION = (ctx, builder) -> {
        final SettlementData data = SettlementData.get(ctx.getSource().getServer());
        final Nation nation = typedNation(ctx, data);
        final List<String> names = new ArrayList<>();
        if (nation != null) {
            for (UUID id : nation.members()) {
                final Settlement held = data.byId(id);
                if (held != null && !id.equals(nation.seat())) {
                    names.add(held.name());
                }
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    // Nations with anything pending, for `accept` / `reject`.
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_PENDING_NATIONS = (ctx, builder) -> {
        final SettlementData data = SettlementData.get(ctx.getSource().getServer());
        final Set<String> names = new java.util.LinkedHashSet<>();
        for (MembershipInvite invite : data.invites()) {
            final Nation nation = data.nation(invite.nation());
            if (nation != null) {
                names.add(nation.name());
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    // The colonies pending with the nation already typed, for `accept` / `reject`.
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_PENDING_COLONIES = (ctx, builder) -> {
        final SettlementData data = SettlementData.get(ctx.getSource().getServer());
        final Nation nation = typedNation(ctx, data);
        final List<String> names = new ArrayList<>();
        for (MembershipInvite invite : data.invites()) {
            if (nation != null && !invite.nation().equals(nation.id())) {
                continue;
            }
            final Settlement colony = data.byId(invite.colony());
            if (colony != null) {
                names.add(colony.name());
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    // The nation typed into the `name` slot so far, or null. Suggestion providers for a later
    // slot use it to narrow themselves; it must never throw, because a suggestion that throws
    // kills tab completion for the whole command.
    @Nullable
    private static Nation typedNation(CommandContext<CommandSourceStack> ctx, SettlementData data) {
        try {
            return NationService.byName(data.nations(), StringArgumentType.getString(ctx, "name"));
        } catch (IllegalArgumentException absent) {
            return null;
        }
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> nationName(
            SuggestionProvider<CommandSourceStack> suggestions) {
        return Commands.argument("name", StringArgumentType.string()).suggests(suggestions);
    }

    // Named "settlement" rather than "colony" so requireSettlement and the inherited
    // check/found/lease code keep reading the same argument. A settlement IS a colony now —
    // SettlementData.reconcileColonies makes one per Minecolonies colony, named after it.
    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> colonyName(
            SuggestionProvider<CommandSourceStack> suggestions) {
        return Commands.argument("settlement", StringArgumentType.string()).suggests(suggestions);
    }

    // ---- reading ---------------------------------------------------------------------

    private static int list(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        if (data.nations().isEmpty()) {
            source.sendSuccess(() -> Component.literal(
                    "No nations. Grow a colony and /nation found <colony> <name>."), false);
            return 0;
        }
        for (Nation nation : data.nations()) {
            final Settlement seat = data.byId(nation.seat());
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "%-20s capital %-18s %d colon%s  %s spurs  #%06X",
                    nation.name(),
                    seat == null ? "<gone>" : seat.name(),
                    nation.size(), nation.size() == 1 ? "y" : "ies",
                    com.thee.the_e.debug.DebugLog.spurs(nation.treasury()),
                    nation.colour())), false);
        }
        return data.nations().size();
    }

    private static int info(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);

        final Settlement seat = data.byId(nation.seat());
        source.sendSuccess(() -> Component.literal(nation.name()
                + "  capital " + (seat == null ? "<gone>" : seat.name())
                + "  colour #" + String.format(Locale.ROOT, "%06X", nation.colour())
                + "  founded tick " + nation.foundedTick()), false);
        source.sendSuccess(() -> Component.literal("  treasury: "
                + com.thee.the_e.debug.DebugLog.spurs(nation.treasury()) + " spurs"), false);

        final StringBuilder members = new StringBuilder();
        for (UUID id : nation.members()) {
            final Settlement held = data.byId(id);
            if (members.length() > 0) {
                members.append(", ");
            }
            members.append(held == null ? "<gone>" : held.name());
            if (id.equals(nation.seat())) {
                members.append(" (capital)");
            }
        }
        source.sendSuccess(() -> Component.literal("  colonies: " + members), false);

        // WHAT MEMBERSHIP IS WORTH, said where a colony owner deciding whether to accept an
        // invite will look. Money flows to the nation as payment for services, not tribute.
        // Only while nations do anything (economy.nations): with it off a nation is a name, a
        // colour and a border, and listing leases nobody can buy was a promise not kept.
        if (!com.thee.the_e.market.Economy.nationsMechanical()) {
            source.sendSuccess(() -> Component.literal(
                    "  a nation is a name, a colour and a border on the map for now;"
                            + " leases and member benefits are switched off"), false);
        }
        final com.thee.the_e.market.MarketConfig.Nations econ =
                com.thee.the_e.market.MarketData.config().nations();
        if (com.thee.the_e.market.Economy.nationsMechanical()) {
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "  member colonies may lease: soldiers %s spurs, research %s spurs"
                        + "  (/nation lease defence|research <colony>)",
                com.thee.the_e.debug.DebugLog.spurs(econ.defenceCost()),
                com.thee.the_e.debug.DebugLog.spurs(econ.researchCost()))), false);
        source.sendSuccess(() -> Component.literal(
                "  no bridge toll on caravans routed between its colonies;"
                        + " its founder and capital's owner hold the \"Empire\" build rank"
                        + " in member colonies (no command over guards or permissions)"), false);
        }

        int pending = 0;
        for (MembershipInvite invite : data.invites()) {
            if (invite.nation().equals(nation.id())) {
                pending++;
            }
        }
        if (pending > 0) {
            final int shown = pending;
            source.sendSuccess(() -> Component.literal("  " + shown
                    + " invite(s) pending - /nation invites"), false);
        }

        // WHO THIS NATION COULD TAKE IN, shown because the road rule is a PRECONDITION the
        // player cannot otherwise discover: without this line the only way to find out is to
        // invite and read the refusal. An empty answer is said out loud rather than omitted,
        // because an absent line reads as "not applicable".
        if (econ.requireConnection()) {
            final List<String> reachable = new ArrayList<>();
            for (Settlement other : data.all()) {
                if (NationService.holding(data.nations(), other.id()) == null
                        && roadProblem(data, nation, other) == null) {
                    reachable.add(other.name());
                }
            }
            source.sendSuccess(() -> Component.literal(reachable.isEmpty()
                    ? "  could invite: none yet - a colony joins by road, signposted at both"
                            + " gatehouses, to any colony already in the nation"
                    : "  could invite (by road): " + String.join(", ", reachable)), false);
        }
        return nation.size();
    }

    // ---- founding --------------------------------------------------------------------

    private static int check(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Settlement settlement = requireSettlement(ctx, data);
        // A placeholder name that cannot collide, so a readiness check never fails on
        // NAME_TAKEN for a name the player has not chosen yet.
        final NationCharter.Readiness ready = NationCharter.readiness(source.getServer(), data,
                settlement, "\u0000check", source.getPlayer());
        report(source, settlement, ready);
        return ready.ok() ? 1 : 0;
    }

    private static int found(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Settlement settlement = requireSettlement(ctx, data);
        final String name = StringArgumentType.getString(ctx, "nation").trim();
        if (name.isEmpty() || name.length() > 48) {
            source.sendFailure(Component.literal("A nation's name must be 1 to 48 characters"));
            return 0;
        }

        final ServerPlayer player = source.getPlayer();
        final NationCharter.Readiness ready = NationCharter.found(source.getServer(), data,
                settlement, name, player);
        if (!ready.ok()) {
            report(source, settlement, ready);
            return 0;
        }
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s founded, seated at %s - colony \"%s\" with %d citizens and a level %d town hall",
                name, settlement.name(), ready.colonyName(), ready.citizens(),
                ready.townHallLevel())), true);
        return 1;
    }

    // One message for every refusal and for success, carrying the live figures next to the
    // thresholds. A gate that only says no makes a player guess what to grow.
    private static void report(CommandSourceStack source, Settlement settlement,
            NationCharter.Readiness r) {
        final String detail = String.format(Locale.ROOT,
                "%d/%d citizens, town hall %d/%d, %d building(s)",
                r.citizens(), r.minCitizens(), r.townHallLevel(), r.minTownHallLevel(), r.buildings());
        switch (r.result()) {
            case OK -> source.sendSuccess(() -> Component.literal(
                    settlement.name() + " is ready to charter a nation - " + detail), false);
            case NOT_BOUND -> source.sendFailure(Component.literal(
                    settlement.name() + " has no colony record yet. One is made automatically "
                            + "within ten seconds of a colony existing; try again shortly."));
            case NO_COLONY -> source.sendFailure(Component.literal(
                    settlement.name() + " is bound to a colony that no longer exists"));
            case TOO_FEW_CITIZENS -> source.sendFailure(Component.literal(
                    settlement.name() + " needs more citizens - " + detail));
            case TOWN_HALL_TOO_LOW -> source.sendFailure(Component.literal(
                    settlement.name() + " needs a higher town hall - " + detail));
            case ALREADY_HELD -> source.sendFailure(Component.literal(
                    settlement.name() + " already belongs to a nation"));
            case NAME_TAKEN -> source.sendFailure(Component.literal("That nation name is taken"));
            case NOT_ENOUGH_XP -> source.sendFailure(Component.literal(
                    "Chartering a nation costs " + r.xpCost() + " experience levels; you have "
                            + r.playerXp()));
        }
    }

    // ---- membership ------------------------------------------------------------------

    // The founder invites a colony. If that colony had already asked to join, this IS the
    // acceptance, and the colony goes straight in: both sides have now said yes.
    private static int invite(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        final Settlement colony = requireSettlement(ctx, data);
        if (!leads(source, nation) || !canJoin(source, data, nation, colony)) {
            return 0;
        }
        final MembershipInvite existing = data.invite(nation.id(), colony.id());
        if (existing != null && existing.kind() == MembershipInvite.Kind.REQUEST) {
            return complete(source, data, nation, colony);
        }
        data.putInvite(new MembershipInvite(nation.id(), colony.id(),
                MembershipInvite.Kind.INVITE, source.getServer().overworld().getGameTime()));
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s invited %s to join. Its owner answers with /nation accept \"%s\" \"%s\"",
                nation.name(), colony.name(), nation.name(), colony.name())), true);
        // An invite nobody sees is an invite nobody accepts. Carries the exact reply.
        notifyColony(source.getServer(), colony, Component.literal(String.format(Locale.ROOT,
                "[%s] %s invites your colony %s to join it. Answer with"
                        + " /nation accept \"%s\" \"%s\"  (or /nation reject ...)",
                theE.MODID, nation.name(), colony.name(), nation.name(), colony.name())));
        return 1;
    }

    // A colony's owner asks to join. Mirrors `invite`, including the shortcut: if the nation
    // already invited this colony, asking is accepting.
    private static int join(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Settlement colony = requireSettlement(ctx, data);
        final Nation nation = requireNation(ctx, data);
        if (!ownsColony(source, colony) || !canJoin(source, data, nation, colony)) {
            return 0;
        }
        final MembershipInvite existing = data.invite(nation.id(), colony.id());
        if (existing != null && existing.kind() == MembershipInvite.Kind.INVITE) {
            return complete(source, data, nation, colony);
        }
        data.putInvite(new MembershipInvite(nation.id(), colony.id(),
                MembershipInvite.Kind.REQUEST, source.getServer().overworld().getGameTime()));
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s asked to join %s. Its founder answers with /nation accept \"%s\" \"%s\"",
                colony.name(), nation.name(), nation.name(), colony.name())), true);
        notifyLeaders(source.getServer(), data, nation, Component.literal(String.format(
                Locale.ROOT,
                "[%s] The colony %s asks to join %s. Answer with"
                        + " /nation accept \"%s\" \"%s\"  (or /nation reject ...)",
                theE.MODID, colony.name(), nation.name(), nation.name(), colony.name())));
        return 1;
    }

    // Whoever was asked says yes. Which side that is comes off the invite, not the argument
    // order — the arguments are always nation then colony.
    private static int accept(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        final Settlement colony = requireSettlement(ctx, data);
        final MembershipInvite invite = data.invite(nation.id(), colony.id());
        if (invite == null) {
            source.sendFailure(Component.literal("Nothing is pending between " + nation.name()
                    + " and " + colony.name() + ". Invite with /nation invite, or ask with"
                    + " /nation join"));
            return 0;
        }
        final boolean allowed = invite.colonyAnswers()
                ? ownsColony(source, colony)
                : leads(source, nation);
        if (!allowed) {
            return 0;
        }
        if (!canJoin(source, data, nation, colony)) {
            // Something changed since the invite was made (a road cut, the colony joined
            // somebody else). The invite can never succeed now, so it goes.
            data.removeInvite(nation.id(), colony.id());
            return 0;
        }
        return complete(source, data, nation, colony);
    }

    // Either side may say no: the one being asked rejects, the one who asked withdraws. Both
    // are the same act — removing the invite — so one command covers both.
    private static int reject(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        final Settlement colony = requireSettlement(ctx, data);
        final MembershipInvite invite = data.invite(nation.id(), colony.id());
        if (invite == null) {
            source.sendFailure(Component.literal("Nothing is pending between " + nation.name()
                    + " and " + colony.name()));
            return 0;
        }
        final boolean asLeader = isLeader(source, nation);
        final boolean asOwner = isOwner(source, colony);
        if (!asLeader && !asOwner) {
            source.sendFailure(Component.literal("Only " + nation.name() + "'s founder or "
                    + colony.name() + "'s owner can do that"));
            return 0;
        }
        data.removeInvite(nation.id(), colony.id());
        source.sendSuccess(() -> Component.literal("The invite between " + nation.name()
                + " and " + colony.name() + " is withdrawn"), true);
        final Component news = Component.literal("[" + theE.MODID + "] The invite between "
                + nation.name() + " and " + colony.name() + " was turned down");
        // Tell whichever side did not do it.
        if (asLeader) {
            notifyColony(source.getServer(), colony, news);
        }
        if (asOwner) {
            notifyLeaders(source.getServer(), data, nation, news);
        }
        return 1;
    }

    // Everything pending that the caller can act on or is waiting for. An operator sees all.
    private static int invites(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        int shown = 0;
        for (MembershipInvite invite : data.invites()) {
            final Nation nation = data.nation(invite.nation());
            final Settlement colony = data.byId(invite.colony());
            if (nation == null || colony == null) {
                continue;
            }
            final boolean asLeader = isLeader(source, nation);
            final boolean asOwner = isOwner(source, colony);
            if (!asLeader && !asOwner) {
                continue;
            }
            // Reported as whose move it is, because that is the only thing a player needs.
            final boolean yourMove = invite.colonyAnswers() ? asOwner : asLeader;
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                    "  %s -> %s  [%s, %s]%s",
                    colony.name(), nation.name(),
                    invite.colonyAnswers() ? "invited by the nation" : "asked by the colony",
                    yourMove ? "yours to answer" : "awaiting their answer",
                    yourMove ? "  /nation accept \"" + nation.name() + "\" \""
                            + colony.name() + "\"" : "")), false);
            shown++;
        }
        if (shown == 0) {
            source.sendSuccess(() -> Component.literal("No invites pending for you"), false);
        }
        return shown;
    }

    // A member colony walks out. Free and immediate — the right to leave is what makes
    // membership safe to accept.
    private static int leave(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Settlement colony = requireSettlement(ctx, data);
        final Nation nation = NationService.holding(data.nations(), colony.id());
        if (nation == null) {
            source.sendFailure(Component.literal(colony.name() + " is in no nation"));
            return 0;
        }
        if (!ownsColony(source, colony)) {
            return 0;
        }
        return removeMember(source, data, nation, colony, false);
    }

    // The founder lets a colony go. Allowed for the same reason leaving is: membership is a
    // mutual agreement, and either side may end it.
    private static int release(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        final Settlement colony = requireSettlement(ctx, data);
        if (!leads(source, nation)) {
            return 0;
        }
        return removeMember(source, data, nation, colony, true);
    }

    private static int removeMember(CommandSourceStack source, SettlementData data, Nation nation,
            Settlement colony, boolean byNation) {
        switch (NationService.leave(nation, colony.id())) {
            case OK -> {
                data.setDirty();
                // Build rights go with membership, at once rather than within the minute.
                SeatRights.reconcile(source.getServer());
                TerritoryService.push(source.getServer());
                source.sendSuccess(() -> Component.literal(colony.name() + " is no longer part of "
                        + nation.name()), true);
                final Component news = Component.literal("[" + theE.MODID + "] " + colony.name()
                        + (byNation ? " was released from " : " has left ") + nation.name());
                if (byNation) {
                    notifyColony(source.getServer(), colony, news);
                } else {
                    notifyLeaders(source.getServer(), data, nation, news);
                }
                return 1;
            }
            case IS_SEAT -> source.sendFailure(Component.literal(colony.name() + " is "
                    + nation.name() + "'s capital. A capital cannot leave its own nation;"
                    + " /nation dissolve \"" + nation.name() + "\" instead"));
            default -> source.sendFailure(Component.literal(colony.name() + " is not part of "
                    + nation.name()));
        }
        return 0;
    }

    // Every refusal a join can meet, checked at invite/request time AND again on accept. The
    // first check exists so nobody waits for an answer to something that could never succeed;
    // the second is the one that matters, because roads get cut and colonies change hands
    // between the two moments.
    private static boolean canJoin(CommandSourceStack source, SettlementData data, Nation nation,
            Settlement colony) {
        final Nation holder = NationService.holding(data.nations(), colony.id());
        if (holder != null) {
            if (holder.id().equals(nation.id())) {
                source.sendFailure(Component.literal(colony.name() + " is already part of "
                        + nation.name()));
            } else if (holder.seat().equals(colony.id())) {
                source.sendFailure(Component.literal(colony.name() + " is the capital of "
                        + holder.name() + ". To join another nation it must dissolve "
                        + holder.name() + " first"));
            } else {
                source.sendFailure(Component.literal(colony.name() + " already belongs to "
                        + holder.name() + " and must leave it first (/nation leave)"));
            }
            return false;
        }
        final String road = roadProblem(data, nation, colony);
        if (road != null) {
            source.sendFailure(Component.literal(road));
            return false;
        }
        return true;
    }

    // Both sides have agreed and canJoin has passed: write it.
    private static int complete(CommandSourceStack source, SettlementData data, Nation nation,
            Settlement colony) {
        final NationService.Result result = NationService.join(data.nations(), nation, colony.id());
        if (result != NationService.Result.OK) {
            source.sendFailure(Component.literal("Refused: " + result));
            return 0;
        }
        data.removeInvite(nation.id(), colony.id());
        data.dropInvitesFor(colony.id());
        // Minecolonies' own diplomacy: the new member and the capital become allies, which
        // only takes effect between connected colonies.
        allyColonies(data, nation, colony);
        // Build rights for the nation's leadership in the new colony, now rather than within
        // the next reconcile minute.
        SeatRights.reconcile(source.getServer());
        TerritoryService.push(source.getServer());
        source.sendSuccess(() -> Component.literal(colony.name() + " has joined "
                + nation.name() + " - " + nation.size() + " colonies"), true);
        notifyNation(source.getServer(), data, nation, Component.literal(String.format(
                Locale.ROOT, "[%s] %s has joined %s - %d colonies",
                theE.MODID, colony.name(), nation.name(), nation.size())));
        return 1;
    }

    // ---- territory -------------------------------------------------------------------

    // Opens the founder's world map in draw mode. The drawing itself happens client-side in
    // XaeroTerritoryLayer and comes back as TerritoryNetwork.SetTerritory, which re-checks
    // everything here; this command only decides who may open the pen.
    private static int borderDraw(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        final ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Only a player can draw on a map"));
            return 0;
        }
        if (!leads(source, nation)) {
            return 0;
        }
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                new TerritoryNetwork.OpenEditor(nation.id(), nation.name()));
        source.sendSuccess(() -> Component.literal("Draw " + nation.name()
                + "'s territory on the map: drag a closed loop around all its colonies, then"
                + " press Enter. It may not overlap another nation's."), false);
        return 1;
    }

    // Back to the automatic outline around the member colonies.
    private static int borderClear(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        if (!leads(source, nation)) {
            return 0;
        }
        nation.clearTerritory();
        TerritoryService.push(source.getServer());
        source.sendSuccess(() -> Component.literal(nation.name()
                + "'s territory is back to the automatic outline"), true);
        return 1;
    }

    private static int dissolve(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final SettlementData data = SettlementData.get(source.getServer());
        final Nation nation = requireNation(ctx, data);
        if (!leads(source, nation)) {
            return 0;
        }
        final String name = nation.name();
        final int released = nation.size() - 1;
        // Told BEFORE the record goes, because afterwards there is no member list to reach.
        notifyNation(source.getServer(), data, nation, Component.literal(
                "[" + theE.MODID + "] " + name + " has been dissolved; its colonies are independent"));
        if (!data.dissolveNation(nation.id())) {
            source.sendFailure(Component.literal("Could not dissolve " + name));
            return 0;
        }
        SeatRights.reconcile(source.getServer());
        TerritoryService.push(source.getServer());
        source.sendSuccess(() -> Component.literal(name + " dissolved"
                + (released > 0 ? " - " + released + " colon" + (released == 1 ? "y" : "ies")
                        + " released" : "")), true);
        return 1;
    }

    // The two things a nation sells its colonies.
    private enum Service {
        DEFENCE,
        RESEARCH
    }

    // A MEMBER COLONY BUYS A SERVICE FROM ITS NATION, and pays for it.
    //
    // (Written when this was vassal -> overlord. Since the 2026-11-22 membership rework the
    // supplier is the colony's own nation, and "vassal" below reads as "member colony"; the
    // economics are unchanged.)
    //
    // THIS IS THE INVERSION, and it is the heart of the economic loop the user set out. Both
    // benefits shipped pointing the other way: research was pushed down to every member for
    // free on a daily timer, and defence was bought by the SEAT on a member's behalf. Neither
    // cost the vassal anything, and neither gave a small player a reason to accumulate money.
    //
    // The loop as the user described it: a quiet colony that farms wheat and nothing else
    // sells that wheat to the empire's trade capital — which has real demand, because the
    // player running the empire is buying up everything to feed a main base — and accumulates
    // a stash of spurs it earned by doing the one thing it does. That stash then buys soldiers
    // and research FROM the empire. The benefit of vassalage is legible precisely because the
    // vassal spends it themselves, rather than receiving a gift it never asked for.
    //
    // It also means the empire's income is service revenue rather than tribute, which is why
    // the levy and the tithe could be retired outright rather than re-based onto trade.
    //
    // WHO PAYS: the SETTLEMENT receiving the service, out of its own treasury — not its
    // nation's. That is where trade income lands, and it keeps the transaction concrete: the
    // holding that wants soldiers is the holding that pays for them.
    //
    // WHO IS PAID: the OVERLORD NATION's treasury. A transfer, not a sink — the spurs stay in
    // the world and move up to the seat that is expected to spend them on campaigns.
    //
    // RAID DIFFICULTY IS STILL NOT WRITABLE, which is why defence is bodies rather than a
    // discount: IRaiderManager exposes getRaidDifficultyModifier() as a read with no setter.
    // Putting mercenaries on the ground is better anyway — it costs something, it is visible,
    // and it does not quietly reduce the threat the pack is built around. And it respects
    // NATIONS.md's Seat power exactly (*"it never commands it, never levies its guards"*):
    // mercenaries are Minecolonies' own hireable squad, bound to the colony that asked.
    //
    // THE COOLDOWN IS MINECOLONIES', NOT OURS. spawnMercenariesInColony refuses silently if
    // the colony hired within 48000 ticks and returns void, so readiness is checked BEFORE
    // payment is taken. Being charged for a squad that never arrived is the one failure this
    // must not have — and the refund below covers the case where the two checks disagree
    // across a tick boundary.
    private static int lease(CommandContext<CommandSourceStack> ctx, Service service)
            throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        // MONEY SHELVED (#11): leases cost spurs and pool the nation's research, both of which
        // are off while a nation is cosmetic (MarketConfig.Economy). EmpireService.offer, the
        // research pool, has no other caller, so this one gate shelves it too.
        if (!com.thee.the_e.market.Economy.nationsMechanical()) {
            source.sendFailure(Component.literal(
                    "Nation leases are switched off for now: nations are cosmetic while money is shelved"));
            return 0;
        }
        final SettlementData data = SettlementData.get(source.getServer());
        final Settlement settlement = requireSettlement(ctx, data);

        final Nation holder = NationService.holding(data.nations(), settlement.id());
        if (holder == null) {
            source.sendFailure(Component.literal(settlement.name()
                    + " belongs to no nation - there is nobody to lease from"));
            return 0;
        }
        // THE COLONY'S OWNER, not the nation's founder: the money comes out of this colony's
        // treasury, so the player whose colony it is decides to spend it.
        if (!ownsColony(source, settlement)) {
            return 0;
        }
        // The supplier is simply the colony's OWN NATION. Under vassalage it was the overlord
        // nation one link up; with one level of membership there is nothing above a colony
        // but the nation it joined.
        final Nation supplier = holder;

        final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            source.sendFailure(Component.literal(settlement.name()
                    + " has no colony record yet. One is made automatically within ten seconds"
                    + " of a colony existing; try again shortly."));
            return 0;
        }
        final com.thee.the_e.colony.ColonyIntegration.ColonyRef colony =
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(
                        ledger.colonyId(), ledger.dimension());

        final com.thee.the_e.market.MarketConfig.Nations econ =
                com.thee.the_e.market.MarketData.config().nations();
        final long cost = service == Service.DEFENCE ? econ.defenceCost() : econ.researchCost();

        // EVERY PRECONDITION BEFORE THE MONEY MOVES. Each service has one that can refuse for
        // a reason the player can act on, and both are cheaper to check than to undo.
        if (service == Service.DEFENCE
                && !com.thee.the_e.colony.ColonyIntegration.mercenariesReady(colony)) {
            source.sendFailure(Component.literal(settlement.name()
                    + " cannot take mercenaries yet - its colony hired within the last two days, "
                    + "or its chunks are not loaded"));
            return 0;
        }
        final String offered = service == Service.RESEARCH
                ? EmpireService.offer(data, supplier, colony)
                : null;
        if (service == Service.RESEARCH && offered == null) {
            source.sendFailure(Component.literal(settlement.name()
                    + " has nothing left to learn from the rest of " + supplier.name()));
            return 0;
        }

        if (cost > 0L && !settlement.canPay(cost)) {
            source.sendFailure(Component.literal(String.format(Locale.ROOT,
                    "%s cannot afford it - needs %s spurs, treasury holds %s",
                    settlement.name(), com.thee.the_e.debug.DebugLog.spurs(cost),
                    com.thee.the_e.debug.DebugLog.spurs(settlement.treasury()))));
            return 0;
        }
        if (cost > 0L) {
            settlement.addTreasury(-cost);
            supplier.deposit(cost);
        }

        final boolean delivered = service == Service.DEFENCE
                ? com.thee.the_e.colony.ColonyIntegration.hireMercenaries(colony)
                : com.thee.the_e.colony.ColonyIntegration.grantResearch(colony, offered);
        if (!delivered) {
            // Refunded rather than trusted. The readiness check above and the delivery call
            // live in different classes and could in principle disagree across a tick
            // boundary, and a colony that paid for nothing is worse than a refusal.
            if (cost > 0L) {
                supplier.withdraw(cost);
                settlement.addTreasury(cost);
            }
            source.sendFailure(Component.literal("Nothing arrived at " + settlement.name()
                    + "; nothing was charged"));
            return 0;
        }
        data.setDirty();

        final String what = service == Service.DEFENCE ? "a mercenary squad" : offered;
        theE.LOGGER.info("[{}] \"{}\" leased {} from \"{}\" for {} spurs", theE.MODID,
                settlement.name(), what, supplier.name(), cost);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "%s leased %s from %s for %s spurs - %s treasury now %s",
                settlement.name(), what, supplier.name(),
                com.thee.the_e.debug.DebugLog.spurs(cost), settlement.name(),
                com.thee.the_e.debug.DebugLog.spurs(settlement.treasury()))), true);
        return 1;
    }

    // Tell every member colony's owner that something happened to their nation.
    //
    // WHY THIS EXISTS (written for vassal offers; the same holds for membership invites): an
    // offer used to arrive in total silence. The only way to find one
    // was to run `/nation vassal offers <your nation>` on the off-chance, which nobody does.
    // An offer nobody sees is an offer nobody accepts, and vassalage is agreement-only — so the
    // whole empire layer was gated behind a command players had no reason to type.
    //
    // DELIVERED TO THE SETTLEMENT OWNERS, which is the only player identity a nation has.
    // `Nation` holds settlement ids, and `Settlement.owner()` is a player uuid; there is no
    // nation-level membership list of players and inventing one would be a second store for a
    // fact the settlements already hold. A nation whose settlements are all unowned reaches
    // nobody, which is correct: nobody is running it.
    //
    // Offline owners are simply missed. A persisted mailbox would be the thorough answer and is
    // deliberately not built — it would need its own SavedData, its own expiry and its own
    // delivery-on-login hook, for a message that is already recoverable with
    // `/nation vassal offers`. The offer itself persists; only the ping is best-effort. What
    // this fixes is the case that actually bit: both players online, one makes an offer, the
    // other has no idea.
    private static void notifyNation(MinecraftServer server, SettlementData data, Nation nation,
            Component message) {
        final Set<UUID> told = new HashSet<>();
        for (UUID held : nation.members()) {
            final Settlement settlement = data.byId(held);
            if (settlement == null || settlement.owner().isEmpty()) {
                continue;
            }
            final UUID owner = settlement.owner().get();
            // One player can own several of a nation's settlements; say it once.
            if (!told.add(owner)) {
                continue;
            }
            final ServerPlayer player = server.getPlayerList().getPlayer(owner);
            if (player != null) {
                player.sendSystemMessage(message);
            }
        }
    }

    // A nation's leadership: its founder and the owner of its capital. Where a request to the
    // NATION is delivered — the other member colonies have no say in who joins.
    private static void notifyLeaders(MinecraftServer server, SettlementData data, Nation nation,
            Component message) {
        final Set<UUID> told = new HashSet<>();
        nation.founder().ifPresent(told::add);
        final Settlement seat = data.byId(nation.seat());
        if (seat != null) {
            seat.owner().ifPresent(told::add);
        }
        for (UUID id : told) {
            final ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null) {
                player.sendSystemMessage(message);
            }
        }
    }

    private static void notifyColony(MinecraftServer server, Settlement colony, Component message) {
        colony.owner().map(id -> server.getPlayerList().getPlayer(id))
                .ifPresent(player -> player.sendSystemMessage(message));
    }

    // Marks a new member and the nation's capital as allies in Minecolonies' own diplomacy.
    // Best-effort: a missing binding or an absent Minecolonies simply means no alliance to set.
    private static void allyColonies(SettlementData data, Nation nation, Settlement colony) {
        final com.thee.the_e.stock.StationLedger a = data.ledgerForSettlement(colony.id());
        final com.thee.the_e.stock.StationLedger b = data.ledgerForSettlement(nation.seat());
        if (a == null || b == null) {
            return;
        }
        com.thee.the_e.colony.ColonyIntegration.confirmAlliance(
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(a.colonyId(), a.dimension()),
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(b.colonyId(), b.dimension()));
    }

    // Is there a ROAD from this colony to ANY colony already in the nation?
    //
    // THE PHYSICAL PREREQUISITE FOR JOINING, kept from vassalage on the user's call
    // (2026-11-22). A Minecolonies colony connection is a signposted, pathfinding-verified
    // route between two gatehouses, and Minecolonies breaks it again if the road is destroyed —
    // so a nation is built on the ground and its extent can be walked.
    //
    // ANY MEMBER, not the capital. Vassalage checked seat to seat, which was right for two
    // capitals agreeing terms. For colonies joining one nation it would force every road back
    // to the capital; this lets a nation grow outward, each new colony connecting to its
    // nearest neighbour inside, which is also what keeps the territory blob contiguous.
    //
    // Returns a human-readable refusal, or null when a road is there.
    @Nullable
    private static String roadProblem(SettlementData data, Nation nation, Settlement colony) {
        if (!com.thee.the_e.market.MarketData.config().nations().requireConnection()) {
            return null;
        }
        final com.thee.the_e.stock.StationLedger joining = data.ledgerForSettlement(colony.id());
        if (joining == null) {
            return colony.name() + " is not bound to a Minecolonies colony";
        }
        final com.thee.the_e.colony.ColonyIntegration.ColonyRef ref =
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(
                        joining.colonyId(), joining.dimension());
        for (UUID member : nation.members()) {
            final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(member);
            if (ledger == null) {
                continue;
            }
            if (com.thee.the_e.colony.ColonyIntegration.areConnected(ref,
                    new com.thee.the_e.colony.ColonyIntegration.ColonyRef(
                            ledger.colonyId(), ledger.dimension()))) {
                return null;
            }
        }
        return colony.name() + " has no road to any colony of " + nation.name()
                + ". Build a road to one of them and link it with colony signs at each"
                + " gatehouse, then try again.";
    }

    // ---- helpers ---------------------------------------------------------------------

    // Whether this source may act for this nation: its founder, or an operator.
    //
    // THE FOUNDER, not the seat settlement's owner. `Settlement.owner` is vestigial —
    // NATION-MODEL-SURVEY.md resolved authority as "the nation owns, a player leads", and
    // made the settlement's owner field the casualty of that. The founder is the lead.
    //
    // A nation with no founder (console-chartered, or a save from before founders were
    // recorded) can only be acted on by an operator, which is the safe reading: nobody has
    // claimed it.
    private static boolean leads(CommandSourceStack source, Nation nation) {
        if (source.hasPermission(2)) {
            return true;
        }
        final ServerPlayer player = source.getPlayer();
        if (player != null && nation.founder().filter(id -> id.equals(player.getUUID())).isPresent()) {
            return true;
        }
        source.sendFailure(Component.literal("Only " + nation.name() + "'s founder can do that"));
        return false;
    }

    // Quiet versions, for commands where EITHER side may act and a failure message from the
    // first check would be wrong.
    private static boolean isLeader(CommandSourceStack source, Nation nation) {
        if (source.hasPermission(2)) {
            return true;
        }
        final ServerPlayer player = source.getPlayer();
        return player != null
                && nation.founder().filter(id -> id.equals(player.getUUID())).isPresent();
    }

    private static boolean isOwner(CommandSourceStack source, Settlement colony) {
        if (source.hasPermission(2)) {
            return true;
        }
        final ServerPlayer player = source.getPlayer();
        return player != null
                && colony.owner().filter(id -> id.equals(player.getUUID())).isPresent();
    }

    // Whether this source may act for this colony: its Minecolonies owner (kept in sync by
    // SettlementData.reconcileColonies), or an operator.
    private static boolean ownsColony(CommandSourceStack source, Settlement colony) {
        if (isOwner(source, colony)) {
            return true;
        }
        source.sendFailure(Component.literal("Only " + colony.name() + "'s owner can do that"));
        return false;
    }

    private static Nation requireNation(CommandContext<CommandSourceStack> ctx, SettlementData data)
            throws CommandSyntaxException {
        final String name = StringArgumentType.getString(ctx, "name");
        final Nation nation = NationService.byName(data.nations(), name);
        if (nation == null) {
            throw new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(
                    Component.literal("No nation called \"" + name + "\"")).create();
        }
        return nation;
    }

    private static Settlement requireSettlement(CommandContext<CommandSourceStack> ctx, SettlementData data)
            throws CommandSyntaxException {
        final String name = StringArgumentType.getString(ctx, "settlement");
        final Settlement settlement = data.byName(name);
        if (settlement == null) {
            throw new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(
                    Component.literal("No settlement called \"" + name + "\"")).create();
        }
        return settlement;
    }
}
