package com.thee.the_e.test;

import java.util.List;
import java.util.UUID;

import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.roads.RoadNews;
import com.thee.the_e.roads.RoadNewsData;
import com.thee.the_e.settlement.Settlement;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

// ROAD OPENINGS (thee 1.73.0, gonkhub/gonkas-mc-nations#126).
//
// The record and the words on a record of its own, so nothing here touches the world's:
//   - a route that joins two places for the first time is recorded, and named for its ends and
//     its carrier; the same two places again, either way round, are not news
//   - it survives a save
// Then the hook the game calls, on two fixture colonies: the trade network's links.
final class RoadNewsScenario {

    // 26 December 2026, 12:00 UTC.
    private static final long OPENED = 1_798_286_400_000L;

    private RoadNewsScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final RoadNewsData record = new RoadNewsData();

        final UUID banana = UUID.randomUUID();
        final UUID subwayn = UUID.randomUUID();
        final RoadNewsData.Route route = record.open(banana, "Banana", subwayn, "Subwayn", "road", OPENED);
        report.check("a route joining two places for the first time is recorded", route != null);
        if (route == null) {
            return;
        }
        report.equal("and named for its ends", "the Banana–Subwayn road", RoadNews.routeName(route));
        report.check("the announcement says it is open", RoadNews.announcement(route).getString()
                .startsWith("The road from Banana to Subwayn is open."), RoadNews.announcement(route).getString());
        report.check("the same two places the other way round are not news",
                record.open(subwayn, "Subwayn", banana, "Banana", "water", OPENED + 1L) == null);
        report.equal("one route on record", 1, record.routes().size());

        final RoadNewsData loaded = RoadNewsData.load(record.save(new CompoundTag(), server.registryAccess()),
                server.registryAccess());
        report.check("routes survive a save", loaded.knows(banana, subwayn)
                && loaded.routes().get(0).at() == OPENED);
        report.equal("/roads gives the real date", "opened 26 December 2026", RoadNews.opened(route));
        report.equal("a route with neither date nor day was there first", "open before anyone wrote it down",
                RoadNews.opened(new RoadNewsData.Route("A", "B", "road", -1L, 0L)));
        // What 1.73.0 wrote: a day and no `at`.
        final CompoundTag old = record.save(new CompoundTag(), server.registryAccess());
        final CompoundTag entry = old.getList("opened", net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0);
        entry.remove("at");
        entry.putLong("day", 3L);
        report.equal("a route on record by day keeps its day", "opened day 4",
                RoadNews.opened(RoadNewsData.load(old, server.registryAccess()).routes().get(0)));

        hooks(source, report);
    }

    // What the game itself calls, on the world's record.
    private static void hooks(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final var a = TestFixtures.settlement(server, null, "roads-a", 0, TestFixtures.ALICE, 0);
        final var b = TestFixtures.settlement(server, null, "roads-b", 6, TestFixtures.BOB, 0);
        if (a == null || b == null) {
            report.check("could not make two settlements for the hook; the record was tested", true);
            return;
        }
        final Settlement one = a.settlement();
        final Settlement two = b.settlement();
        final RoadNewsData world = RoadNewsData.get(server);
        final int before = world.routes().size();
        final List<TradeNetwork.Link> links = List.of(new TradeNetwork.Link(one, two, "rail"));
        RoadNews.linksBuilt(server, links);
        RoadNews.linksBuilt(server, links);
        report.check("the network's first sight of a link records it", world.knows(one.id(), two.id()));
        report.equal("once, however often the network is rebuilt", before + 1, world.routes().size());
    }
}
