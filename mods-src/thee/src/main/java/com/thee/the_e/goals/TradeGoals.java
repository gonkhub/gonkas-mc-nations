package com.thee.the_e.goals;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.outpost.Outpost;
import com.thee.the_e.outpost.OutpostData;
import com.thee.the_e.outpost.Outposts;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

// GOALS FOR COLONIES AND TRADE (thee 1.75.0, gonkhub/gonkas-mc-nations#150): the "Trade" page of the
// advancements screen, data/thee/advancement/trade. Nothing else in the game says that a Caravan
// Station exists or what it is for.
//
// Every one has minecraft:impossible criteria and is given from here. Trade goes on while its owner
// is away, so a goal is written down first (TradeGoalsData) and given at once or on their next join.
//
// What a player HAS (a station, an outpost) is read off the world every ten seconds, so places that
// were there before this page count. What HAPPENS (a sale, a link) is reported as it does.
//
// Data and server code only: no registry entry and no packet, so a client without this build joins.
public final class TradeGoals {
    public static final String ROOT = "root";
    public static final String STATION = "station";
    public static final String LINK_ROAD = "link_road";
    public static final String LINK_SEA = "link_sea";
    public static final String LINK_RAIL = "link_rail";
    public static final String SALE = "sale";
    public static final String DELIVERY = "delivery";
    public static final String LONG_HAUL = "long_haul";
    public static final String COUNTER = "counter";
    public static final String MAYOR = "mayor";
    public static final String OUTPOST = "outpost";
    public static final String CAMP = "camp";

    public static final List<String> ALL = List.of(ROOT, STATION, LINK_ROAD, LINK_SEA, LINK_RAIL, SALE, DELIVERY,
            LONG_HAUL, COUNTER, MAYOR, OUTPOST, CAMP);

    // How far goods go for LONG_HAUL, in blocks. Its description says the number.
    public static final int LONG_HAUL_BLOCKS = 10_000;

    private static final String CRITERION = "done";
    private static final long EVERY_TICKS = 200L;

    private TradeGoals() {
    }

    // ---- what happens --------------------------------------------------------------------

    // The trade network has worked out who is joined to whom.
    public static void linksBuilt(MinecraftServer server, Collection<TradeNetwork.Link> links) {
        for (TradeNetwork.Link link : links) {
            final String goal = switch (link.mode()) {
                case "rail" -> LINK_RAIL;
                case "water" -> LINK_SEA;
                default -> LINK_ROAD;
            };
            link.a().owner().ifPresent(owner -> earn(server, owner, goal));
            link.b().owner().ifPresent(owner -> earn(server, owner, goal));
        }
    }

    // Goods `seller` was paid for have reached `buyer`. Moving goods between two places of one's own
    // is a delivery, and not a sale.
    public static void delivered(MinecraftServer server, Settlement seller, Settlement buyer) {
        final boolean far = CaravanService.distanceBetween(seller, buyer) >= LONG_HAUL_BLOCKS;
        final UUID from = seller.owner().orElse(null);
        final UUID to = buyer.owner().orElse(null);
        if (from != null) {
            if (!from.equals(to)) {
                earn(server, from, SALE);
            }
            if (far) {
                earn(server, from, LONG_HAUL);
            }
        }
        if (to != null) {
            earn(server, to, DELIVERY);
            if (far) {
                earn(server, to, LONG_HAUL);
            }
        }
    }

    // `player` has it now: given if they are here, and otherwise when they next join.
    public static void earn(MinecraftServer server, UUID player, String goal) {
        if (!TradeGoalsData.get(server).add(player, goal)) {
            return;
        }
        final ServerPlayer online = server.getPlayerList().getPlayer(player);
        if (online != null) {
            give(online, goal);
        }
    }

    // ---- what a player has ---------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % EVERY_TICKS == 0L) {
            look(server);
        }
    }

    public static void look(MinecraftServer server) {
        final SettlementData data = SettlementData.get(server);
        for (Settlement settlement : data.all()) {
            final UUID owner = settlement.owner().orElse(null);
            // An outpost trades through a station of its own, which is not one anybody built.
            if (owner != null && data.hasStation(settlement) && !Outposts.isOutpost(server, settlement.id())) {
                earn(server, owner, STATION);
            }
        }
        for (Outpost outpost : OutpostData.get(server).all()) {
            earn(server, outpost.owner(), OUTPOST);
            if (Outposts.camp(outpost)) {
                earn(server, outpost.owner(), CAMP);
            }
        }
    }

    // ---- giving --------------------------------------------------------------------------

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && !(player instanceof FakePlayer)) {
            // The first goal is only the page itself, so that it is there to read on day one.
            give(player, ROOT);
            for (String goal : TradeGoalsData.get(player.server).of(player.getUUID())) {
                give(player, goal);
            }
        }
    }

    public static ResourceLocation id(String goal) {
        return ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade/" + goal);
    }

    // Does nothing when they have it already.
    public static void give(ServerPlayer player, String goal) {
        final AdvancementHolder holder = player.server.getAdvancements().get(id(goal));
        if (holder != null) {
            player.getAdvancements().award(holder, CRITERION);
        }
    }
}
