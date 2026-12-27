package com.thee.the_e.test;

import java.util.List;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.goals.TradeGoals;
import com.thee.the_e.goals.TradeGoalsData;
import com.thee.the_e.market.Economy;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

// GOALS FOR COLONIES AND TRADE (thee 1.75.0, gonkhub/gonkas-mc-nations#150).
//
//   - every goal is on the page, under a parent that is too, and says how
//   - a link, a sale, a delivery and a long haul go to the right owners; goods between two places
//     of one's own are no sale
//   - a station already standing counts
//   - a goal earned while away is kept through a save, and can be given to a player
final class TradeGoalsScenario {

    // Not a colony number anything else uses.
    private static final int LEDGER = -150_150;

    private TradeGoalsScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        for (String goal : TradeGoals.ALL) {
            final AdvancementHolder holder = server.getAdvancements().get(TradeGoals.id(goal));
            report.check("the page has " + goal, holder != null && holder.value().display().isPresent()
                    && !holder.value().display().get().getDescription().getString().isBlank()
                    && (goal.equals(TradeGoals.ROOT) ? holder.value().parent().isEmpty()
                            : holder.value().parent().map(server.getAdvancements()::get).isPresent()), "");
        }

        final UUID ann = UUID.randomUUID();
        final UUID ben = UUID.randomUUID();
        final TradeGoalsData record = TradeGoalsData.get(server);
        final var a = TestFixtures.settlement(server, null, "goals-a", 0, ann, 0);
        final var b = TestFixtures.settlement(server, null, "goals-b", 6, ben, 0);
        if (a == null || b == null) {
            report.skip("could not make two settlements");
            return;
        }
        final Settlement one = a.settlement();
        final Settlement two = b.settlement();
        final SettlementData data = SettlementData.get(server);
        try {
            one.setOwner(ann);
            two.setOwner(ben);
            record.forget(ann);
            record.forget(ben);

            TradeGoals.linksBuilt(server, List.of(new TradeNetwork.Link(one, two, "water")));
            report.check("both ends of a sea lane have it", record.of(ann).equals(List.of(TradeGoals.LINK_SEA))
                    && record.of(ben).equals(List.of(TradeGoals.LINK_SEA)), record.of(ann) + " " + record.of(ben));

            // Through the one place every sale ends, whatever carried it.
            Economy.settleSale(server, data, one, two, 100L, 0L, server.overworld().getGameTime());
            report.check("the seller has a sale, and not a delivery", record.of(ann).contains(TradeGoals.SALE)
                    && !record.of(ann).contains(TradeGoals.DELIVERY), "" + record.of(ann));
            report.check("the buyer has a delivery, and not a sale", record.of(ben).contains(TradeGoals.DELIVERY)
                    && !record.of(ben).contains(TradeGoals.SALE), "" + record.of(ben));
            report.check("near places are no long haul", !record.of(ann).contains(TradeGoals.LONG_HAUL), "");

            record.forget(ann);
            two.setOwner(ann);
            TradeGoals.delivered(server, one, two);
            report.equal("between two places of one's own, only a delivery", List.of(TradeGoals.DELIVERY),
                    record.of(ann));

            two.setOwner(null);
            record.forget(ann);
            TradeGoals.delivered(server, one, two);
            report.equal("a colony with no mayor is somebody else", List.of(TradeGoals.SALE), record.of(ann));

            final Settlement far = data.create("theetest_goals_far", one.dimension(),
                    one.center().offset(TradeGoals.LONG_HAUL_BLOCKS + 1, 0, 0));
            try {
                TradeGoals.delivered(server, one, far);
                report.check("goods from 10,000 blocks away are a long haul",
                        record.of(ann).contains(TradeGoals.LONG_HAUL), "" + record.of(ann));
            } finally {
                data.remove(far.id());
            }

            record.forget(ann);
            TradeGoals.look(server);
            report.check("no station, no goal for one", data.hasStation(one)
                    || !record.of(ann).contains(TradeGoals.STATION), "" + record.of(ann));
            final StationLedger ledger = data.ledgerForColonyOrCreate(LEDGER, one.dimension());
            ledger.addStation(one.center());
            ledger.bindSettlement(one.id());
            TradeGoals.look(server);
            report.check("a station already standing counts", record.of(ann).contains(TradeGoals.STATION),
                    "station=" + data.hasStation(one) + " " + record.of(ann));

            TradeGoals.earn(server, ann, TradeGoals.COUNTER);
            final TradeGoalsData loaded = TradeGoalsData.load(record.save(new CompoundTag(), server.registryAccess()),
                    server.registryAccess());
            report.equal("what was earned while away survives a save", record.of(ann), loaded.of(ann));
            report.check("and is only earned once", !record.add(ann, TradeGoals.COUNTER), "");
        } finally {
            final StationLedger ledger = data.ledgerForSettlement(one.id());
            if (ledger != null) {
                java.util.List.copyOf(ledger.stations()).forEach(ledger::removeStation);
                ledger.bindSettlement(null);
            }
            record.forget(ann);
            record.forget(ben);
        }

        // A real ServerPlayer, though nobody is behind it: NeoForge gives a FakePlayer no advancements.
        final ServerPlayer player = new ServerPlayer(server, server.overworld(),
                new GameProfile(UUID.randomUUID(), "theetest_goals"), ClientInformation.createDefault());
        try {
            TradeGoals.earn(server, player.getUUID(), TradeGoals.COUNTER);
            report.check("a goal earned while away is not given yet", !has(player, TradeGoals.COUNTER), "");
            TradeGoals.onLogin(new PlayerEvent.PlayerLoggedInEvent(player));
            report.check("joining gives the page", has(player, TradeGoals.ROOT), "");
            report.check("and the goal earned while away", has(player, TradeGoals.COUNTER), "");
            report.check("and nothing else", !has(player, TradeGoals.STATION), "");
        } finally {
            player.getAdvancements().stopListening();
            record.forget(player.getUUID());
        }
    }

    private static boolean has(ServerPlayer player, String goal) {
        final AdvancementHolder holder = player.server.getAdvancements().get(TradeGoals.id(goal));
        return holder != null && player.getAdvancements().getOrStartProgress(holder).isDone();
    }
}
