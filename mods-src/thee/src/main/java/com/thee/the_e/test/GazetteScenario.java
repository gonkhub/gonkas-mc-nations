package com.thee.the_e.test;

import java.util.List;
import java.util.UUID;

import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.gazette.Gazette;
import com.thee.the_e.gazette.GazetteData;
import com.thee.the_e.settlement.Settlement;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;

// THE GAZETTE (thee 1.73.0, gonkhub/gonkas-mc-nations#126).
//
// The record and the words on a Gazette of its own, so nothing here touches the world's:
//   - a route that joins two places for the first time is recorded, and named for its ends and
//     its carrier; the same two places again, either way round, are not news, even days later
//   - the biggest delivery of the day is the one the dispatch names
//   - the dispatch is made at the next dawn and not before, and says what happened
//   - a day with nothing in it prints nothing; what is wanted is not news on its own
//   - a player has the dispatch unread until they read it
//   - all of it survives a save
// Then the hooks the game calls, on two fixture colonies: the trade network's links and a delivery.
final class GazetteScenario {

    private GazetteScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final GazetteData gazette = new GazetteData();
        report.check("the first look at the clock prints nothing", gazette.dawn(10L) == null);

        final UUID banana = UUID.randomUUID();
        final UUID subwayn = UUID.randomUUID();
        final GazetteData.Route route = gazette.open(banana, "Banana", subwayn, "Subwayn", "road", true);
        report.check("a route joining two places for the first time is recorded", route != null);
        if (route == null) {
            return;
        }
        report.equal("and named for its ends", "the Banana–Subwayn road", Gazette.routeName(route));
        report.check("the same two places the other way round are not news",
                gazette.open(subwayn, "Subwayn", banana, "Banana", "water", true) == null);
        report.equal("the day has one route", 1, gazette.today().routes().size());

        gazette.delivered("minecraft:iron_ingot", 12, "Subwayn", "Banana");
        gazette.delivered("minecraft:bread", 64, "Banana", "Subwayn");
        gazette.delivered("minecraft:wheat", 30, "Banana", "Subwayn");
        final GazetteData.Delivery biggest = gazette.today().biggest();
        report.check("the biggest delivery of the day is kept", biggest != null && biggest.count() == 64
                && biggest.item().equals("minecraft:bread"), String.valueOf(biggest));
        gazette.wanted("minecraft:cobblestone", 40, "Banana");

        report.check("nothing is printed before dawn", gazette.dawn(10L) == null);
        final GazetteData.Day issue = gazette.dawn(11L);
        report.check("dawn prints the day's news", issue != null);
        if (issue == null) {
            return;
        }
        final String text = text(Gazette.dispatch(issue));
        report.check("the dispatch names the route", text.contains("The Banana–Subwayn road opened."), text);
        report.check("and the biggest delivery", text.contains("64") && text.contains("from Banana to Subwayn"),
                text);
        report.check("and what is wanted", text.contains("40 asked for around Banana"), text);
        report.check("the headline leads with the route",
                Gazette.headline(issue).getString().contains("Banana–Subwayn road"),
                Gazette.headline(issue).getString());
        report.equal("the latest dispatch is this one", issue, gazette.latest());

        final UUID reader = UUID.randomUUID();
        report.check("a player has it unread", gazette.unread(reader));
        gazette.markRead(reader);
        report.check("until they read it", !gazette.unread(reader));

        report.check("the next day starts empty", Gazette.dispatch(gazette.today()).isEmpty());
        gazette.wanted("minecraft:cobblestone", 99, "Banana");
        report.check("a day with only wants in it prints nothing", gazette.dawn(12L) == null);
        report.check("a quiet day prints nothing", gazette.dawn(13L) == null);
        report.check("the route is still not news later",
                gazette.open(banana, "Banana", subwayn, "Subwayn", "rail", true) == null);
        report.equal("the latest dispatch is still the last real one", issue.issue(), gazette.latest().issue());

        final GazetteData loaded = GazetteData.load(gazette.save(new CompoundTag(), server.registryAccess()),
                server.registryAccess());
        report.check("routes survive a save", loaded.knows(banana, subwayn));
        report.check("the dispatch survives a save", loaded.latest() != null
                && text(Gazette.dispatch(loaded.latest())).equals(text), String.valueOf(loaded.latest()));
        report.check("and who has read it", !loaded.unread(reader) && loaded.unread(UUID.randomUUID()));

        hooks(source, report);
    }

    // What the game itself calls, on the world's Gazette.
    private static void hooks(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        if (!Gazette.enabled()) {
            report.check("the Gazette is switched off here; the hooks are not run", true);
            return;
        }
        final var a = TestFixtures.settlement(server, null, "gazette-a", 0, TestFixtures.ALICE, 0);
        final var b = TestFixtures.settlement(server, null, "gazette-b", 6, TestFixtures.BOB, 0);
        if (a == null || b == null) {
            report.check("could not make two settlements for the hooks; the record was tested", true);
            return;
        }
        final Settlement one = a.settlement();
        final Settlement two = b.settlement();
        final GazetteData world = GazetteData.get(server);
        final int before = world.routes().size();
        final List<TradeNetwork.Link> links = List.of(new TradeNetwork.Link(one, two, "rail"));
        Gazette.linksBuilt(server, links);
        Gazette.linksBuilt(server, links);
        report.check("the network's first sight of a link records it", world.knows(one.id(), two.id()));
        report.equal("once, however often the network is rebuilt", before + 1, world.routes().size());

        Gazette.delivered(server, Items.EMERALD, 1_000_000, one, two);
        final GazetteData.Delivery biggest = world.today().biggest();
        report.check("a delivery the game reports is the day's biggest", biggest != null
                && biggest.count() == 1_000_000 && biggest.to().equals(two.name()), String.valueOf(biggest));
    }

    private static String text(List<Component> lines) {
        final StringBuilder out = new StringBuilder();
        for (Component line : lines) {
            out.append(line.getString()).append('\n');
        }
        return out.toString();
    }
}
