package com.thee.the_e.test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.Shipment;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.caravan.TradeNetworkData;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.mayor.EnvoyData;
import com.thee.the_e.mayor.Envoys;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// ENVOYS (thee 1.73.0, #131, mayor/Envoys). Three colonies with bare-ledger stations and harness
// roads, as TradeNetworkScenario builds them: Giver (runs itself) - Near (a player's) - Far (a
// player's, further along). Whether a colony runs itself is stood in for (Envoys.setTestHooks),
// since the rig's colonies are not Minecolonies colonies, and so is whether anyone is online.
//   - nobody online: nothing is sent, and the day is looked at again when someone is
//   - one gift goes to the nearest player colony: what it asks for first, then the biggest
//     surpluses, at most three kinds and 32 of each; nothing it is not selling
//   - the goods leave the giver's station at once, and reach the receiver only on arrival
//   - on arrival the owner's line names the goods
//   - no second gift before 7 days, and one on the 7th
//   - nothing sent with no surplus
//   - nothing sent to a colony that runs itself (the nearer one skipped for the next, then none)
final class EnvoysScenario {

    private static final int GIVER_COLONY = -951_001;
    private static final int NEAR_COLONY = -951_002;
    private static final int FAR_COLONY = -951_003;

    private EnvoysScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture gFix = TestFixtures.settlement(server, null, "Giver", 0, null, 0);
        final TestFixtures.Fixture nFix = TestFixtures.settlement(server, null, "Near", 20, null, 0);
        final TestFixtures.Fixture fFix = TestFixtures.settlement(server, null, "Far", 40, null, 0);
        if (gFix == null || nFix == null || fFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement giver = gFix.settlement();
        final Settlement near = nFix.settlement();
        final Settlement far = fFix.settlement();
        final StationLedger lg = station(data, giver, GIVER_COLONY);
        final StationLedger ln = station(data, near, NEAR_COLONY);
        final StationLedger lf = station(data, far, FAR_COLONY);
        giver.setOwner(null);
        near.setOwner(UUID.randomUUID());
        far.setOwner(UUID.randomUUID());
        RoadRoute.harnessRoad(giver, near);
        RoadRoute.harnessRoad(near, far);
        TradeNetwork.invalidate();
        final EnvoyData book = EnvoyData.get(server);
        final long lastDay = book.lastDay();
        final Set<UUID> running = new HashSet<>(Set.of(giver.id()));
        final boolean[] online = {false};
        Envoys.setTestHooks(s -> running.contains(s.id()), () -> online[0]);
        try {
            check(server, data, report, book, giver, near, far, lg, running, online);
        } finally {
            Envoys.setTestHooks(null, null);
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            ColonyDemand.clearTestWants();
            final Set<UUID> ours = Set.of(giver.id(), near.id(), far.id());
            for (CaravanJob job : List.copyOf(data.stagingJobs())) {
                if (ours.contains(job.originId())) {
                    data.removeStagingJob(job);
                }
            }
            for (Shipment shipment : List.copyOf(TradeNetworkData.get(server).shipments())) {
                if (ours.contains(shipment.buyerId())) {
                    TradeNetwork.lost(server, shipment.id(), shipment.remaining(), "test cleanup");
                }
            }
            ours.forEach(book::forget);
            book.setLastDay(lastDay);
            empty(data, giver, lg);
            empty(data, near, ln);
            empty(data, far, lf);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report, EnvoyData book,
            Settlement giver, Settlement near, Settlement far, StationLedger lg, Set<UUID> running,
            boolean[] online) {
        report.check("envoys are on", Envoys.enabled());
        report.equal("a gift every 7 days", 7, Envoys.everyDays());
        // Days well clear of whatever the world's own clock last looked at.
        final long day = Math.max(0L, book.lastDay()) + 1_000L;

        // The giver's station: four goods on sale, one shelved but not for sale.
        lg.setAutoExport(Map.of(Items.COBBLESTONE, 100, Items.GRANITE, 80, Items.SAND, 20, Items.OAK_LOG, 10));
        data.stock(giver).deposit(Items.COBBLESTONE, 100);
        data.stock(giver).deposit(Items.GRANITE, 80);
        data.stock(giver).deposit(Items.SAND, 20);
        data.stock(giver).deposit(Items.OAK_LOG, 10);
        data.stock(giver).deposit(Items.DIRT, 200);
        // Near asks for sand.
        ColonyDemand.setTestWants(near.id(), List.of(new ColonyIntegration.Want(Items.SAND,
                stack -> stack.is(Items.SAND), 64)));

        report.equal("dirt it is not selling is not spare", 0, Envoys.spare(lg, Items.DIRT));
        report.equal("cobblestone on sale is", 100, Envoys.spare(lg, Items.COBBLESTONE));

        // ---- nobody online ----
        report.equal("nobody online: nothing sent", 0, Envoys.dawn(server, day));
        report.equal("and the giver keeps its cobblestone", 100, data.stock(giver).count(Items.COBBLESTONE));

        // ---- the gift ----
        online[0] = true;
        final List<Settlement> path = Envoys.nearestReceiver(server, data, giver);
        report.check("the nearest player colony is Near", path != null && path.get(path.size() - 1) == near,
                "path=" + (path == null ? "none" : path.size()));
        report.equal("someone online: one gift", 1, Envoys.dawn(server, day));
        report.equal("the same day again sends nothing", 0, Envoys.dawn(server, day));
        final List<Shipment> gifts = giftsTo(server, near);
        report.equal("three kinds", 3, gifts.size());
        report.equal("sand first, all 20 of it, because Near asks for it", 20, amount(gifts, Items.SAND));
        report.equal("then 32 cobblestone", 32, amount(gifts, Items.COBBLESTONE));
        report.equal("and 32 granite", 32, amount(gifts, Items.GRANITE));
        report.equal("not the smallest surplus", 0, amount(gifts, Items.OAK_LOG));
        report.check("no money on any of it", gifts.stream().allMatch(s -> s.payment() == 0L && s.freight() == 0L));
        report.equal("the goods left the giver", 68, data.stock(giver).count(Items.COBBLESTONE));
        report.equal("sand gone from it", 0, data.stock(giver).count(Items.SAND));
        report.equal("dirt untouched", 200, data.stock(giver).count(Items.DIRT));
        report.equal("nothing at Near yet", 0, data.stock(near).count(Items.COBBLESTONE));
        report.equal("it is on its way", 32, data.inboundCargo(near.id(), Items.COBBLESTONE));
        report.equal("Far gets nothing", 0, giftsTo(server, far).size());

        // ---- arrival ----
        final long now = server.overworld().getGameTime();
        for (Shipment gift : gifts) {
            final CaravanJob leg = leg(data, giver, near, gift.id());
            report.check("a caravan leg is staged for the " + gift.item(), leg != null);
            if (leg != null) {
                data.removeStagingJob(leg);
            }
            TradeNetwork.arrived(server, data, gift.id(), near, gift.item(), gift.remaining(), now);
        }
        report.equal("Near's station has the cobblestone", 32, data.stock(near).count(Items.COBBLESTONE));
        report.equal("and the sand", 20, data.stock(near).count(Items.SAND));
        report.equal("every shipment of it closed", 0, giftsTo(server, near).size());
        final String line = Envoys.lastLine();
        report.check("the owner's line names the giver and the goods", line != null
                && line.startsWith(giver.name() + "'s mayor sends a gift: ") && line.contains("20 ")
                && line.contains("32 ") && line.endsWith("."),
                "line=" + line);

        // ---- once a week ----
        report.equal("no second gift the next day", 0, Envoys.dawn(server, day + 1));
        report.equal("nor on the sixth", 0, Envoys.dawn(server, day + 6));
        report.equal("but on the seventh", 1, Envoys.dawn(server, day + 7));
        report.equal("granite and cobblestone again", 32, amount(giftsTo(server, near), Items.GRANITE));
        report.equal("oak logs, now the sand is gone", 10, amount(giftsTo(server, near), Items.OAK_LOG));
        closeAll(server, near);

        // ---- no surplus ----
        lg.setAutoExport(Map.of());
        report.equal("nothing on sale: nothing spare", Map.of(), Envoys.choose(server, data, giver, near));
        report.equal("and nothing sent", 0, Envoys.dawn(server, day + 14));
        report.equal("the dirt stays", 200, data.stock(giver).count(Items.DIRT));

        // ---- a receiver that runs itself ----
        lg.setAutoExport(Map.of(Items.COBBLESTONE, 100, Items.GRANITE, 80));
        running.add(near.id());
        final List<Settlement> past = Envoys.nearestReceiver(server, data, giver);
        report.check("with Near running itself the gift would go on to Far",
                past != null && past.get(past.size() - 1) == far, "");
        running.add(far.id());
        report.check("with both running themselves there is nobody to give to",
                Envoys.nearestReceiver(server, data, giver) == null);
        report.equal("and nothing is sent", 0, Envoys.dawn(server, day + 21));
        report.equal("the giver keeps its goods", 36, data.stock(giver).count(Items.COBBLESTONE));

        // ---- a record from before the world's age was the clock (#144) ----
        final CompoundTag tag = book.save(new CompoundTag(), server.registryAccess());
        // The rig's own world may still hold a record 1.73.0 wrote.
        tag.putBoolean("game_clock", true);
        report.equal("this build's record is left alone", Long.valueOf(day + 7), rebased(tag, server, 5L, giver));
        tag.remove("game_clock");
        report.equal("1.73.0's counts its last gift as today", Long.valueOf(5L), rebased(tag, server, 5L, giver));

        // ---- the clock set back ----
        report.equal("a clock set back sends nothing", 0, Envoys.dawn(server, day + 2));
        report.equal("and starts the week again from that day", Long.valueOf(day + 2),
                EnvoyData.get(server).lastGift(giver.id()));
    }

    private static Long rebased(CompoundTag tag, MinecraftServer server, long today, Settlement giver) {
        final EnvoyData loaded = EnvoyData.load(tag, server.registryAccess());
        loaded.toGameClock(today);
        return loaded.lastGift(giver.id());
    }

    private static List<Shipment> giftsTo(MinecraftServer server, Settlement receiver) {
        return TradeNetworkData.get(server).shipments().stream()
                .filter(s -> s.gift().isPresent() && s.buyerId().equals(receiver.id())).toList();
    }

    private static int amount(List<Shipment> gifts, Item item) {
        return gifts.stream().filter(s -> s.item() == item).mapToInt(Shipment::remaining).sum();
    }

    private static void closeAll(MinecraftServer server, Settlement receiver) {
        for (Shipment s : giftsTo(server, receiver)) {
            TradeNetwork.lost(server, s.id(), s.remaining(), "test");
        }
        final SettlementData data = SettlementData.get(server);
        for (CaravanJob job : List.copyOf(data.stagingJobs())) {
            if (job.destinationId().equals(receiver.id()) && job.shipmentId().isPresent()) {
                data.removeStagingJob(job);
            }
        }
    }

    private static CaravanJob leg(SettlementData data, Settlement from, Settlement to, UUID shipment) {
        for (CaravanJob job : data.stagingJobs()) {
            if (job.originId().equals(from.id()) && job.destinationId().equals(to.id())
                    && job.shipmentId().map(shipment::equals).orElse(false)) {
                return job;
            }
        }
        return null;
    }

    private static StationLedger station(SettlementData data, Settlement settlement, int colony) {
        final StationLedger ledger = data.ledgerForColonyOrCreate(colony, settlement.dimension());
        ledger.addStation(settlement.center());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }

    private static void empty(SettlementData data, Settlement settlement, StationLedger ledger) {
        for (var entry : Map.copyOf(ledger.goods()).entrySet()) {
            data.stock(settlement).withdraw(entry.getKey(), entry.getValue());
        }
        List.copyOf(ledger.quotas().keySet()).forEach(item -> ledger.setQuota(item, 0));
        ledger.setFetching(Map.of());
        ledger.setAutoExport(Map.of());
        List.copyOf(ledger.stations()).forEach(ledger::removeStation);
        ledger.bindSettlement(null);
    }
}
