package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StockSource;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.market.TreasuryService;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

// Dispatch and arrival logic for NPC caravans (ECONOMY_DESIGN.md §6.6).
public final class CaravanService {
    // Cross-dimension shipments are a TOWNSHIP capability, achieved without a special
    // case: the notional distance below is larger than any lower tier's reach, so only a
    // Township's 25,000 can span it.

    // Travel-time placeholders, to be tuned in Phase 2 against observed play. The shape
    // matters more than the numbers: time scales with distance so distant frontier hubs
    // are genuinely slower to service, which is what keeps player couriers worth paying.
    //
    // THESE THREE ARE THE CARAVAN'S WALKING SPEED, and the only one there is. The porter you
    // see on the road has no AI and never walks: CaravanPresence stands it wherever
    // progress(gameTime) says the record is, so the record's duration IS how fast it moves.
    // Its MOVEMENT_SPEED attribute is never read.
    //
    // Sped up 2.5x in 1.47.0 (2026-11-23, "walk way too slow"). Was 2400 + 20/block,
    // capped at 168,000: about 1 block per second. All three are divided by exactly 2.5,
    // not just the per-block rate, so the visible pace is 2.5x on EVERY route. BASE_TICKS
    // is spread across the whole walk by progress()'s linear lerp, so leaving it at 2400
    // would have made short routes noticeably less than 2.5x faster. The cap moves too, so
    // very long routes are also 2.5x faster instead of all hitting the old ceiling.
    //
    // EVERYTHING QUOTED AGAINST travelTicks FOLLOWS, deliberately (the user's call):
    // provisions (provisionsRequired), claim expiry and the mounted factor. A 2.5x shorter
    // journey eats about 2.5x less food. Loss chance and freight are priced on DISTANCE,
    // not time, so they do not move.
    private static final long BASE_TICKS = 960L;
    private static final long TICKS_PER_BLOCK = 8L;
    private static final long MAX_TICKS = 67_200L;
    // Cross-dimension shipments get a flat notional distance; comparing coordinates
    // across dimensions is meaningless (and nether coordinates would understate it).
    private static final int CROSS_DIMENSION_DISTANCE = 12_000;

    // Arrivals are checked on an interval rather than every tick. Settlements are sparse
    // (§6.1 expects 2-4 real hubs) so this is already cheap, and a one-second granularity
    // is far below the resolution of a multi-minute journey.
    private static final int CHECK_INTERVAL_TICKS = 20;

    // Safety valve only — see the dispatch loop. Never expected to bind in normal play.
    private static final int MAX_DISPATCH_PASSES = 64;

    // How many REFUSED matches a hub will walk past before giving up on its scan.
    //
    // Added 2026-08-26, when the merchant leg (resaleDemand) exposed the bug this fixes. A
    // match can fail for reasons its SCORE knows nothing about — overwhelmingly
    // BUYER_CANNOT_AFFORD, a starving neighbour whose desperate project scores highest and
    // can never pay for it — and the loop below used to `break` on the first one. That did
    // not skip a shipment, it ended the hub's entire pass: observed live as TestBridge
    // repeating "-> SWEEPFOOD refused (BUYER_CANNOT_AFFORD)" every scan while eight
    // perfectly affordable loads, including one it had just bought stock for, sat unshipped.
    //
    // This is the same guard the deleted hall counter carried since it was
    // built, with the same constant and the same argument written out in its header — the
    // hall learned it first and the caravan scan never got the fix. Refused triples are
    // remembered for the rest of the hub's scan, so the loop cannot spin re-picking the
    // match that just failed, and both this and MAX_DISPATCH_PASSES still bound it.
    private static final int MAX_ATTEMPTS_PER_PASS = 8;

    private static final long TICKS_PER_DAY = 24000L;

    // Items a caravan may be provisioned with beyond anything carrying a vanilla FOOD data
    // component. Datapack-editable, same pattern as MarketData.NEVER_TRADED — see the tag's
    // own comment for why the FOOD component alone was not enough.
    public static final net.minecraft.tags.TagKey<Item> PROVISIONS = net.minecraft.tags.TagKey.create(
            net.minecraft.core.registries.Registries.ITEM,
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(theE.MODID, "caravan_provisions"));

    // THE SADDLE-ON-THE-SHELF RULE IS GONE (#7, the user's call). Up to 1.47.0 any item in
    // `thee:caravan_tack` on the origin's station made a caravan "mounted": faster and safer,
    // with no animal anywhere. A caravan now rides a real horse out of the colony's Stable, or
    // walks. See Mounts.
    private CaravanService() {
    }

    // Stable horses already set aside for staged jobs, so two shipments never count, or take,
    // the same horse.
    static java.util.Set<UUID> reservedHorses(SettlementData data) {
        final java.util.Set<UUID> out = new java.util.HashSet<>();
        for (CaravanJob job : data.stagingJobs()) {
            job.mountId().ifPresent(out::add);
        }
        return out;
    }

    // How many more items a caravan from `origin` could carry right now because of the horse
    // it would take (its bags and cart). Zero when the colony has no Stable, no suitable horse,
    // or the Stable is not loaded.
    public static int mountCapacity(MinecraftServer server, SettlementData data, Settlement origin) {
        final net.minecraft.world.entity.animal.horse.AbstractHorse horse =
                Mounts.best(server, data, origin, reservedHorses(data));
        return horse == null ? 0 : Mounts.capacityOf(horse);
    }

    // The horse for a shipment staged now, set aside until it departs.
    private static Optional<UUID> reserveHorse(MinecraftServer server, SettlementData data, Settlement origin) {
        final net.minecraft.world.entity.animal.horse.AbstractHorse horse =
                Mounts.best(server, data, origin, reservedHorses(data));
        return horse == null ? Optional.empty() : Optional.of(horse.getUUID());
    }

    // The same, for a leg of a routed sale staged by TradeNetwork.
    static Optional<UUID> reserveHorseFor(MinecraftServer server, SettlementData data, Settlement origin) {
        return reserveHorse(server, data, origin);
    }

    // Takes a horse for a caravan leaving NOW: the one set aside for it if it is still in its
    // Stable, otherwise the best one free, otherwise none (the caravan walks).
    private static Optional<Mount> takeHorse(MinecraftServer server, SettlementData data, Settlement origin,
            Optional<UUID> reserved) {
        net.minecraft.world.entity.animal.horse.AbstractHorse horse =
                reserved.map(id -> Mounts.find(server, origin, id)).orElse(null);
        if (horse == null) {
            horse = Mounts.best(server, data, origin, reservedHorses(data));
        }
        if (horse == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(Mounts.take(horse));
    }

    // ---- who walks it (thee 1.72.0, gonkhub/gonkas-mc-nations#116) ---------------------------
    //
    // THE USER'S RULING, 2026-12-12: "The colony's crew comes for them." An outpost has no
    // colonists, so nobody there can load a cart and walk it. A load leaving an outpost by road
    // is FETCHED: the colony at the other end of the leg sends its own crew out and back, eating
    // from its own station and riding a horse from its own Stable. The outpost needs no food and
    // no Stable, and the colony pays no freight for a haul it ran itself.
    //
    // Nothing about this is saved. Whether a load is fetched is read off where it starts, every
    // time it is asked, so a job staged before a world updated behaves the same as one after.

    // Does this settlement have no colony behind it?
    public static boolean isOutpost(SettlementData data, Settlement settlement) {
        final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(settlement.id());
        return ledger != null && ledger.isOutpost();
    }

    // Whose crew walks a road leg from `from` to `to`: `from`'s own, unless `from` is an outpost,
    // and then `to`'s. (Two outposts have no road between them: RoadRoute.outpostRoad.)
    public static Settlement hauler(SettlementData data, Settlement from, Settlement to) {
        return isOutpost(data, from) ? to : from;
    }

    // The same for a staged job, or null when that settlement is gone.
    @Nullable
    private static Settlement hauler(SettlementData data, CaravanJob job) {
        final Settlement origin = data.byId(job.originId());
        if (origin == null || !isOutpost(data, origin)) {
            return origin;
        }
        return data.byId(job.destinationId());
    }

    // What the buyer is charged for the haul on top of the goods: nothing when the goods start
    // at an outpost, because the haul is then the buyer's own (or a colony's on the way to it),
    // and an outpost has nobody to pay for walking.
    static long roadFreight(SettlementData data, Settlement from, long payment, int distance) {
        return isOutpost(data, from) ? 0L : MarketData.config().caravanStaging().freight(payment, distance);
    }

    // The road a fetching crew walks: out along `loaded` backwards, and home along it.
    private static List<BlockPos> outAndBack(List<BlockPos> loaded) {
        final List<BlockPos> walk = new ArrayList<>(loaded);
        java.util.Collections.reverse(walk);
        walk.addAll(loaded.subList(Math.min(1, loaded.size()), loaded.size()));
        return List.copyOf(walk);
    }

    // Can anything carry goods from `from` to `to` right now: a train or vessel serving the
    // pair, or a road a caravan can walk (#7).
    static boolean canCarry(MinecraftServer server, SettlementData data, Settlement from, Settlement to) {
        return com.thee.the_e.freight.FreightService.shouldFreight(server, data, from, to)
                || caravanRoute(server, data, from, to) != null;
    }

    // What counts as caravan provisions. DELIBERATELY BROADER than the strict edibility
    // test, which answers a different question: a citizen cannot eat a hay bale, but a
    // caravan is certainly provisioned by one.
    //
    // The strict predicate was once shared between the two, and that was a real deadlock. A
    // settlement's shelves fill with whatever players and trade put there — hay bales, wheat,
    // seeds — while anything carrying a FOOD component gets eaten. An origin could therefore
    // sit on thousands of items and still, correctly under the strict check, hold zero
    // "food", so every job staged from it froze permanently.
    //
    // The strict half is `Famine.isEdible`: a positive nutrition value.
    public static boolean isProvision(Item item) {
        return com.thee.the_e.market.Famine.isEdible(item)
                || item.builtInRegistryHolder().is(PROVISIONS);
    }

    public static int distanceBetween(Settlement from, Settlement to) {
        if (from.dimension() != to.dimension()) {
            return CROSS_DIMENSION_DISTANCE;
        }
        return (int) Math.sqrt(from.center().distSqr(to.center()));
    }

    // The freight part of a caravan's single `payment` figure, which carries goods + freight
    // together (dispatch, promoteToTransit). Recovered with the same rate that added it:
    // total = goods x (1 + rate), so freight = total - total / (1 + rate). Exact to the rounding
    // of a spur, which is all settleSale needs to keep the market fee and the mint off the freight.
    static long freightShare(long total, int distance) {
        if (total <= 0L) {
            return 0L;
        }
        final double rate = MarketData.config().caravanStaging().freight(1_000_000L, distance) / 1_000_000.0D;
        if (rate <= 0.0D) {
            return 0L;
        }
        return Math.max(0L, total - Math.round(total / (1.0D + rate)));
    }

    // On foot, straight line. What the operator command and the trade log quote; a real
    // caravan is timed over its sign path (footTicks / mountedTicks).
    public static long travelTicks(Settlement from, Settlement to) {
        return footTicks(distanceBetween(from, to));
    }

    // On foot over `blocks` of road: the 1.47.0 walking pace.
    public static long footTicks(double blocks) {
        long ticks = BASE_TICKS + (long) Math.ceil(blocks * TICKS_PER_BLOCK);
        return Math.min(ticks, MAX_TICKS);
    }

    // Riding a horse that covers `blocksPerSecond`, over `blocks` of road (#7: travel time
    // comes from the horse's own speed). Never slower than walking the same road.
    public static long mountedTicks(double blocks, double blocksPerSecond) {
        if (blocksPerSecond <= 0.0D) {
            return footTicks(blocks);
        }
        long ticks = BASE_TICKS + (long) Math.ceil(blocks / blocksPerSecond * 20.0D);
        return Math.min(ticks, footTicks(blocks));
    }

    // How long this leg takes over `route` with or without `mount`. An empty route (a caravan
    // saved before #7) is the straight line.
    static long legTicks(Settlement from, Settlement to, List<BlockPos> route, Optional<Mount> mount) {
        final double blocks = route.size() >= 2 ? RoadRoute.length(route) : distanceBetween(from, to);
        return mount.map(m -> mountedTicks(blocks, m.speed())).orElseGet(() -> footTicks(blocks));
    }

    // The sign path a caravan from `from` to `to` would walk, or null when there is none and
    // so no caravan may go (#7).
    //
    // A road the Sculk has spread across is no road (1.68.0, sculk/SculkRoutes): this is the one
    // place every "is there a road" question comes through - the scan, each leg as it leaves, a
    // relay's two halves, the trade network's links - so cutting it here cuts it for all of them.
    // A caravan already on the road keeps the route it set out with and arrives.
    @Nullable
    public static List<BlockPos> caravanRoute(MinecraftServer server, SettlementData data, Settlement from,
            Settlement to) {
        final List<BlockPos> route = RoadRoute.find(server, data, from, to);
        return route != null && com.thee.the_e.sculk.SculkRoutes.cut(server, data, from.dimension(), route)
                ? null : route;
    }

    // The length of road a caravan between these two would walk: the sign path where there is
    // one, the straight line otherwise.
    static double roadLength(MinecraftServer server, SettlementData data, Settlement from, Settlement to) {
        final List<BlockPos> route = caravanRoute(server, data, from, to);
        return route != null ? RoadRoute.length(route) : distanceBetween(from, to);
    }

    // Decides, once, whether this caravan is lost en route and if so when.
    //
    // Returning a TICK rather than a boolean is what lets the loss happen at a
    // plausible point in the journey - a player escorting a doomed caravan sees it
    // taken somewhere along the road, not snapped out of existence on arrival. It also
    // means the outcome survives a restart unchanged, because it is a number in the
    // save rather than a dice roll waiting to be repeated.
    private static Optional<Long> rollFailure(MinecraftServer server, Settlement from, Settlement to,
            boolean mounted, long departedTick, long arrivesTick) {
        MarketConfig.CaravanTravel config = MarketData.config().caravanTravel();
        double chance = config.lossChancePerThousandBlocks() * (distanceBetween(from, to) / 1000.0D);
        if (mounted) {
            chance *= config.mountedLossFactor();
        }
        chance = Math.min(chance, config.maxLossChance());
        if (chance <= 0.0D) {
            return Optional.empty();
        }
        net.minecraft.util.RandomSource random = server.overworld().getRandom();
        if (random.nextDouble() >= chance) {
            return Optional.empty();
        }
        // Strictly after departure so a caravan is never lost in the same tick it left,
        // which would look like a dispatch failure rather than a road ambush.
        long span = Math.max(1L, arrivesTick - departedTick);
        return Optional.of(departedTick + 1L + (long) (random.nextDouble() * Math.max(0L, span - 1L)));
    }

    // The one place a Caravan is built. Everything that is decided at the moment of
    // departure - mount, travel time, whether it will survive - is decided here, so no
    // dispatch path can accidentally skip one of them.
    //
    // The mount and the route are decided by the caller (#7): the horse has to be TAKEN out of
    // its Stable, which only the code that knows which horse was set aside can do, and the route
    // has already been asked for to decide whether a caravan may go at all.
    private static Caravan depart(MinecraftServer server, SettlementData data, UUID originId,
            UUID destinationId, Settlement legFrom, Settlement legTo, Map<Item, Integer> cargo,
            long payment, Optional<UUID> finalDestinationId, long gameTime, boolean returnLeg,
            List<BlockPos> route, Optional<Mount> mount) {
        return depart(server, data, originId, destinationId, legFrom, legTo, cargo, payment, finalDestinationId,
                gameTime, returnLeg, route, mount, Optional.empty());
    }

    private static Caravan depart(MinecraftServer server, SettlementData data, UUID originId,
            UUID destinationId, Settlement legFrom, Settlement legTo, Map<Item, Integer> cargo,
            long payment, Optional<UUID> finalDestinationId, long gameTime, boolean returnLeg,
            List<BlockPos> route, Optional<Mount> mount, Optional<UUID> shipmentId) {
        if (legFrom.id().equals(originId) && !cargo.isEmpty()) {
            com.thee.the_e.stock.StationStats.sent(data, originId, cargo, true);
        }
        boolean mounted = mount.isPresent();
        long arrives = gameTime + legTicks(legFrom, legTo, route, mount);
        return new Caravan(UUID.randomUUID(), originId, destinationId, cargo, gameTime, arrives,
                payment, finalDestinationId, mounted,
                rollFailure(server, legFrom, legTo, mounted, gameTime, arrives), returnLeg,
                route, mount, Optional.empty(), 0.0D, shipmentId);
    }

    public enum DispatchResult {
        OK,
        SAME_SETTLEMENT,
        NOTHING_TO_SEND,
        BUYER_CANNOT_AFFORD,
        // One end has no caravan station, so it has no frontage onto the trade network at
        // all. DISTINCT FROM NOTHING_TO_SEND on purpose: "this town holds no wheat" and
        // "this town cannot trade" send an operator looking at completely different things,
        // and collapsing them is the mistake the deleted Availability enum was invented to
        // avoid and then inherited by this layer when it went.
        NO_STATION,
        // No signposted Minecolonies road between the two, and no train or vessel to carry the
        // goods instead (#7). A caravan only goes where somebody built a road.
        NO_ROAD,
        // Only a player's order wants these goods, and the price is over the order's cap
        // (thee 1.51.0, #33; OrderBook.priceAllowed).
        OVER_PRICE_CAP,
        // The puppet mayor runs the buyer and has spent its daily budget (#121; mayor/MayorBudget).
        MAYOR_BUDGET_SPENT
    }

    public record Dispatch(DispatchResult result, int shipped, long travelTicks, long payment) {
        public boolean ok() {
            return result == DispatchResult.OK;
        }
    }

    // Moves goods out of `from` immediately and puts them on the road. `initiator` is the
    // settlement whose Township status authorises the shipment: for a send that is the
    // origin, for a request it is the destination.
    public static Dispatch dispatch(MinecraftServer server, SettlementData data, Settlement initiator,
            Settlement from, Settlement to, Item item, int amount, long gameTime) {
        return dispatch(server, data, initiator, from, to, item, amount, gameTime, false, null, null);
    }

    // The real body. Only the return-leg path passes true, and it is the one caller
    // that must not let its own arrival start the cycle again.
    //
    // `route` and `mount` are the return leg's: the crew walks home the way it came, on the
    // horse it came on. Null for everyone else, who must have a sign path (#7) and takes a
    // horse from the origin's Stable if one is free.
    private static Dispatch dispatch(MinecraftServer server, SettlementData data, Settlement initiator,
            Settlement from, Settlement to, Item item, int amount, long gameTime, boolean returnLeg,
            @Nullable List<BlockPos> route, @Nullable Optional<Mount> mount) {
        if (from.id().equals(to.id())) {
            return new Dispatch(DispatchResult.SAME_SETTLEMENT, 0, 0L, 0L);
        }
        final List<BlockPos> path = route != null ? route : caravanRoute(server, data, from, to);
        if (path == null) {
            return new Dispatch(DispatchResult.NO_ROAD, 0, 0L, 0L);
        }

        // Both ends must have a caravan station: that is the colony's frontage onto the
        // trade network, and NATIONS.md makes it the eligibility rule ("no station, no
        // frontage, no trade"). Resolved ONCE here and threaded through, rather than asked
        // for again at each withdraw, so a station broken mid-shipment cannot make one half
        // of this method see a different store from the other half.
        if (!data.hasStation(from) || !data.hasStation(to)) {
            return new Dispatch(DispatchResult.NO_STATION, 0, 0L, 0L);
        }
        final com.thee.the_e.stock.SettlementStock fromStock = data.stock(from);

        // Price the load at what it is worth to the buyer, then bound it by what the
        // origin can actually supply AND what the destination can actually pay for.
        int available = Math.min(amount, fromStock.count(item));
        if (available <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }

        // A caravan is a sale INTO the destination, so it is priced with the destination's
        // sell-to-settlement rate — which also conveniently bounds the load by how much
        // room the buyer actually has. An item with no entry in the price table still
        // ships; it simply moves for free.
        long payment = 0L;
        int shipQuantity = available;
        // SAME NATION: FREE (thee 1.45.0). No price, no freight, and so no treasury check --
        // an empire's colonies share goods rather than sell them to each other. The caravan
        // still travels at the ordinary pace; only the bill goes.
        final boolean imperial = com.thee.the_e.market.Economy.freeBetween(data.nations(), from.id(), to.id());
        PricingEngine.Quote quote = imperial ? null : PricingEngine.quote(server, to, item, available,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (quote != null) {
            if (quote.isEmpty()) {
                return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
            }
            shipQuantity = quote.filled();
            payment = Math.round(quote.total());
            if (!OrderBook.priceAllowed(server, data, to, item, quote.averageUnit())) {
                return new Dispatch(DispatchResult.OVER_PRICE_CAP, 0, 0L, 0L);
            }
            // GOODS PLUS FREIGHT, which is what is actually charged below. Checking the goods
            // alone (before thee 1.44.0) let a buyer short of the freight through, and
            // Settlement.addTreasury floors at zero rather than going into debt -- so the
            // unpaid freight was simply never collected while the origin was still paid it on
            // arrival. Coin from nowhere, on the one money path that is meant to be closed.
            long due = payment + roadFreight(data, from, payment, distanceBetween(from, to));
            if (!to.canPay(due)) {
                return new Dispatch(DispatchResult.BUYER_CANNOT_AFFORD, 0, 0L, due);
            }
            if (com.thee.the_e.mayor.MayorBudget.refuses(server, data, to, due)) {
                return new Dispatch(DispatchResult.MAYOR_BUDGET_SPENT, 0, 0L, due);
            }
        }

        // Withdraw goods and coin together, so nothing is ever in two places at once.
        int shipped = fromStock.withdraw(item, shipQuantity);
        if (shipped <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }
        // An export counts as somebody wanting it, exactly like a player purchase — §6.3d
        // is explicit that a caravan keeps stock fresh. Without this a settlement whose
        // entire trade is with other settlements would watch its goods spoil regardless.
        fromStock.markFresh(item, gameTime);
        // The buyer pays the freight charge as well as the goods, and the origin collects both
        // on arrival because the origin ran the caravan. Same rule as the staged path.
        long freight = imperial ? 0L : roadFreight(data, from, payment, distanceBetween(from, to));
        to.addTreasury(-(payment + freight));
        com.thee.the_e.stock.StationStats.spent(data, to.id(), payment + freight);
        com.thee.the_e.mayor.MayorBudget.charged(server, data, to, payment + freight);

        // Goods sent from an outpost by hand (the operator's command) are fetched like any other:
        // the buyer's crew walks out and back, and is home when it arrives (#116). A crew already
        // standing at the outpost on its way home (`route` given) just walks home.
        final boolean fetch = route == null && isOutpost(data, from);
        final Optional<Mount> riding = mount != null ? mount
                : takeHorse(server, data, hauler(data, from, to), Optional.empty());
        Caravan caravan = depart(server, data, from.id(), to.id(), from, to,
                Map.of(item, shipped), payment + freight, Optional.empty(), gameTime, returnLeg || fetch,
                fetch ? outAndBack(path) : path, riding);
        long travel = caravan.arrivesTick() - gameTime;
        data.addCaravan(caravan);

        TreasuryService.recordTrade(to, payment, gameTime);
        return new Dispatch(DispatchResult.OK, shipped, travel, payment);
    }


    // The bridge's toll for providing a route, or ZERO when the route passes through the
    // buyer's own empire.
    //
    // "No extra tax for routing a caravan through a city that is part of the empire." An
    // empire charging its own members a toll for passage is the thing that makes no sense —
    // and it is the third benefit of membership, alongside shared research and funded
    // defence. The buyer still pays for the GOODS, and still pays FREIGHT: the haul costs
    // what it costs, and freight is paid to whoever actually performed it (the origin
    // colony, whose caravan ran it). Only the toll goes.
    //
    // KEYED ON THE BRIDGE AND THE BUYER, not on all three ends, because the buyer is who pays
    // it. A seller routing through an empire-mate to reach an outside buyer should still see
    // that buyer charged — the outsider is not a member and the bridge's service to them is
    // real. The reverse is the case this exists for: a vassal buying goods that happen to
    // route through its own overlord's city.
    //
    // Returns the fee rather than a boolean so every caller gets the waiver by construction;
    // a boolean would be one more thing each relay path could forget to check.
    private static long bridgeToll(SettlementData data, long goodsPayment, Settlement bridge,
            Settlement buyer) {
        if (com.thee.the_e.market.Economy.freeBetween(data.nations(), bridge.id(), buyer.id())) {
            return 0L;
        }
        return Math.round(goodsPayment * MarketData.config().caravans().relayFeeFraction());
    }

    // Two settlements can trade directly when THERE IS A WAY BETWEEN THEM: a road, or a rail
    // line. Nothing else. Public so the bridging scan and the route display ask the same
    // question.
    //
    // TIER REACH IS GONE (2026-11-20, the user's call), and this is the change that retired
    // `SettlementTier` altogether. Reach used to be a radius per tier — 1,000 blocks at
    // outpost out to 1,000,000 at township — so trade range was bought with spurs and
    // measured as the crow flies over terrain nobody had to cross. The user's objection was
    // exact: *"we don't really need the trade reach mechanic, because players are going to
    // have to build roads anyways."*
    //
    // WHAT A ROAD IS HERE: a Minecolonies colony connection. A player places a colony sign at
    // each gatehouse, Minecolonies runs a real pathfinding job between the two colonies, the
    // connection exists only if a walkable route is found, and it is torn down again if the
    // road is broken. So a trade route is now a thing in the world that somebody built and
    // somebody else could cut — which is what the survey always wanted from links and what
    // `thee 1.19.0` already made vassalage depend on. One mechanic, two uses.
    //
    // AND RAIL, unchanged: two colonies with a Create station beside a caravan-station hut and
    // both on the same track graph can trade however far apart they are. Rail is the trunk
    // network; a road is the local one.
    //
    // AND WATER OR LAND BY VESSEL (thee 1.46.0): two colonies one player-built vehicle - a boat,
    // airship or Offroad cart - has docked at both within the last week. See freight/Vessels.
    // Checked last: it is thee's own record, but a pair with a road or rail rarely needs it.
    //
    // ROAD FIRST, RAIL SECOND. Both are in-memory graph queries and neither is expensive, but
    // the connection map is a plain map lookup while the rail query walks Create's graphs.
    //
    // WITHOUT MINECOLONIES there are no roads, so rail is the only network. Note this is
    // checked explicitly rather than leaning on `ColonyIntegration.areConnected`, which
    // answers TRUE when Minecolonies is absent — a sane default for the vassalage gate it was
    // written for, and exactly the wrong one here, where it would make every settlement in
    // the world trade with every other.
    public static boolean linkedDirectly(MinecraftServer server, SettlementData data,
            MarketConfig.Caravans config, Settlement a, Settlement b) {
        if (com.thee.the_e.colony.ColonyIntegration.isAvailable() && byRoad(data, a, b)) {
            return true;
        }
        if (com.thee.the_e.rail.RailLinks.linked(server, data, a, b, config.railStationRange())) {
            return true;
        }
        return com.thee.the_e.freight.Vessels.linked(server, a, b);
    }

    // Is there a Minecolonies colony connection between these two settlements' colonies?
    //
    // Indirect connections count, so a chain of roads is one network and a far settlement
    // reached through a neighbour is reachable. A settlement with no colony bound has no
    // gatehouse to sign and therefore no road.
    public static boolean byRoad(SettlementData data, Settlement a, Settlement b) {
        final com.thee.the_e.stock.StationLedger ledgerA = data.ledgerForSettlement(a.id());
        final com.thee.the_e.stock.StationLedger ledgerB = data.ledgerForSettlement(b.id());
        if (ledgerA == null || ledgerB == null) {
            return false;
        }
        // An outpost has no colony to be connected: its road is one that passes near it (#116).
        if (ledgerA.isOutpost() || ledgerB.isOutpost()) {
            final MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
            return server != null && RoadRoute.find(server, data, a, b) != null;
        }
        return com.thee.the_e.colony.ColonyIntegration.areConnected(
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(
                        ledgerA.colonyId(), ledgerA.dimension()),
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(
                        ledgerB.colonyId(), ledgerB.dimension()));
    }

    // The closest settlement that can reach BOTH `a` and `b` directly, or null if none can.
    // "Closest" by total leg distance, so a shorter (and therefore faster) relay route wins
    // when more than one settlement could bridge the pair.
    @Nullable
    private static Settlement findBridge(MinecraftServer server, SettlementData data,
            List<Settlement> all, MarketConfig.Caravans config, Settlement a, Settlement b) {
        Settlement best = null;
        int bestTotal = Integer.MAX_VALUE;
        for (Settlement candidate : all) {
            if (candidate.id().equals(a.id()) || candidate.id().equals(b.id())) {
                continue;
            }
            // Both legs of a relay are WALKED (freight never relays), so both need a sign path
            // (#7). A bridge reached only by rail or water cannot pass a caravan on.
            if (caravanRoute(server, data, a, candidate) == null
                    || caravanRoute(server, data, candidate, b) == null) {
                continue;
            }
            int total = distanceBetween(a, candidate) + distanceBetween(candidate, b);
            if (total < bestTotal) {
                bestTotal = total;
                best = candidate;
            }
        }
        return best;
    }

    // One settlement in range of another, either directly or through a bridge - the
    // information item 1's "settlements in range" display is built from. `viaName` is
    // empty for a direct link.
    // `centre`/`dimension` are carried so the client can offer "view on map" (item 3,
    // second patch) — a Xaero waypoint needs real coordinates, not just a distance.
    // `byRail` says WHY a direct route exists: the pair is on a shared Create track graph
    // rather than merely within tier reach. Worth carrying rather than recomputing, because
    // "this route only exists because of your railway" is the single most useful thing an
    // operator can be told when a line goes down and trade stops with it.
    // `tollFree` says a BRIDGED route passes through the buyer's own empire, so the bridge
    // charges nothing for passage. Carried rather than recomputed for the same reason
    // `byRail` is: "this route is cheap because of your empire" is the single most useful
    // thing to be able to tell a player about it.
    // `byVessel` is the vessel kind ("ship", "cart", "airship") when the route exists only
    // because a vessel runs it, else "" (thee 1.46.0).
    public record RouteInfo(String name, int distance, boolean direct, boolean byRail, String byVessel,
            String viaName, boolean tollFree, BlockPos centre, ResourceKey<Level> dimension) {
    }

    // Every other settlement this one could trade with right now, sorted nearest first.
    // Deliberately answers "could", not "currently is" - it is the same reachability the
    // caravan scan itself uses, surfaced for a player standing at the market rather than
    // computed only when a match happens to clear the minimum load.
    public static List<RouteInfo> reachableSettlements(MinecraftServer server, SettlementData data,
            MarketConfig.Caravans config, Settlement self) {
        List<Settlement> all = new ArrayList<>(data.all());
        List<RouteInfo> result = new ArrayList<>();
        for (Settlement other : all) {
            if (other.id().equals(self.id())) {
                continue;
            }
            int dist = distanceBetween(self, other);
            // Road first, then rail, in the same order `linkedDirectly` checks them, so the
            // reported reason is the reason the scan itself would act on. A route reported as
            // "by rail" that actually works by road would send an operator to inspect a
            // railway that has nothing to do with it.
            boolean inRange = com.thee.the_e.colony.ColonyIntegration.isAvailable()
                    && byRoad(data, self, other);
            boolean byRail = !inRange
                    && com.thee.the_e.rail.RailLinks.linked(server, data, self, other,
                            config.railStationRange());
            String byVessel = inRange || byRail ? "" : com.thee.the_e.freight.Vessels.linkKind(server, self, other);
            if (inRange || byRail || !byVessel.isEmpty()) {
                result.add(new RouteInfo(other.name(), dist, true, byRail, byVessel, "", false,
                        other.center(), other.dimension()));
                continue;
            }
            Settlement bridge = findBridge(server, data, all, config, self, other);
            if (bridge != null) {
                // `self` is the buyer in this reading — routes are listed from its point of
                // view, and the buyer is who the toll would be charged to.
                boolean tollFree = com.thee.the_e.market.Economy.freeBetween(
                        data.nations(), bridge.id(), self.id());
                result.add(new RouteInfo(other.name(), dist, false, false, "", bridge.name(), tollFree,
                        other.center(), other.dimension()));
            }
        }
        result.sort(Comparator.comparingInt(RouteInfo::distance));
        return result;
    }

    // Dispatches goods between two settlements that cannot reach each other directly, by
    // way of a bridge that can reach both. The bridge never buys the goods for its own
    // warehouse - it is paid a fee, on top of the goods' own price, for providing the route.
    //
    // The buyer (`to`) pays the full amount - goods plus fee - up front, exactly as a direct
    // dispatch withholds payment at dispatch. The bridge's fee is credited immediately: its
    // service (accepting custody and forwarding) is rendered the moment the first leg
    // departs, independent of whether the goods ever actually complete the second leg. The
    // goods' own payment travels with the caravan and is released to the true origin only
    // on final arrival, same as every other caravan - see `forwardRelay`.
    public static Dispatch dispatchRelay(MinecraftServer server, SettlementData data, Settlement bridge,
            Settlement from, Settlement to, Item item, int amount, long gameTime) {
        if (from.id().equals(to.id())) {
            return new Dispatch(DispatchResult.SAME_SETTLEMENT, 0, 0L, 0L);
        }

        // Both ends must have a caravan station: that is the colony's frontage onto the
        // trade network, and NATIONS.md makes it the eligibility rule ("no station, no
        // frontage, no trade"). Resolved ONCE here and threaded through, rather than asked
        // for again at each withdraw, so a station broken mid-shipment cannot make one half
        // of this method see a different store from the other half.
        if (!data.hasStation(from) || !data.hasStation(to)) {
            return new Dispatch(DispatchResult.NO_STATION, 0, 0L, 0L);
        }
        final List<BlockPos> firstLeg = caravanRoute(server, data, from, bridge);
        if (firstLeg == null || caravanRoute(server, data, bridge, to) == null) {
            return new Dispatch(DispatchResult.NO_ROAD, 0, 0L, 0L);
        }
        final com.thee.the_e.stock.SettlementStock fromStock = data.stock(from);
        int available = Math.min(amount, fromStock.count(item));
        if (available <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }

        // MONEY SHELVED (#11): a relayed shipment is free end to end, like a direct one, so an
        // unpriced item is no reason to refuse it and there is nothing to charge.
        final boolean free = !com.thee.the_e.market.Economy.enabled();
        PricingEngine.Quote quote = free ? null : PricingEngine.quote(server, to, item, available,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (!free && (quote == null || quote.isEmpty())) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }
        int shipQuantity = free ? available : quote.filled();
        long goodsPayment = free ? 0L : Math.round(quote.total());
        long fee = bridgeToll(data, goodsPayment, bridge, to);
        long total = goodsPayment + fee;
        if (!to.canPay(total)) {
            return new Dispatch(DispatchResult.BUYER_CANNOT_AFFORD, 0, 0L, total);
        }
        if (com.thee.the_e.mayor.MayorBudget.refuses(server, data, to, total)) {
            return new Dispatch(DispatchResult.MAYOR_BUDGET_SPENT, 0, 0L, total);
        }

        int shipped = fromStock.withdraw(item, shipQuantity);
        if (shipped <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }
        fromStock.markFresh(item, gameTime);
        to.addTreasury(-total);
        com.thee.the_e.stock.StationStats.spent(data, to.id(), total);
        com.thee.the_e.mayor.MayorBudget.charged(server, data, to, total);
        // Both of these are no-ops at a zero fee, which is exactly right for an intra-empire
        // route: nothing was charged, so nothing is credited and no standing is earned. A
        // bridge is not owed reputation for a service it provided for free to its own empire,
        // and addTreasury/addReputation both already ignore a non-positive amount.
        bridge.addTreasury(fee);
        com.thee.the_e.stock.StationStats.earned(data, bridge.id(), fee);
        // The bridge earns standing for the reach it provided, valued at the fee it charged —
        // smaller than the origin's credit for the goods themselves, which is the right
        // proportion: providing a route is real work, but it is not supplying the cargo.
        to.addReputation(bridge.id(), bridge.name(), fee, true);

        Caravan caravan = depart(server, data, from.id(), bridge.id(), from, bridge,
                Map.of(item, shipped), goodsPayment, Optional.of(to.id()), gameTime, false,
                firstLeg, takeHorse(server, data, from, Optional.empty()));
        long travel = caravan.arrivesTick() - gameTime;
        data.addCaravan(caravan);

        TreasuryService.recordTrade(to, total, gameTime);
        // The bridge's cut counts as its own trade activity too - relaying is real economic
        // work for the settlement providing the route, and should feed the same activity
        // factor a direct sale would (§6.3's passive-income driver).
        TreasuryService.recordTrade(bridge, fee, gameTime);
        return new Dispatch(DispatchResult.OK, shipped, travel, total);
    }

    // Identical withdrawal/pricing to dispatch() above, but the goods sit in a CaravanJob
    // (staging, ECONOMY_DESIGN.md §6.6) rather than becoming an immediately-travelling
    // Caravan. Used by the automatic scan, which always stages rather than dispatching
    // outright, so a shipment has to be provisioned with food before it moves.
    // dispatch() itself is untouched and stays reachable from the operator command.
    public static Dispatch stageDirect(MinecraftServer server, SettlementData data, Settlement initiator,
            Settlement from, Settlement to, Item item, int amount, long gameTime) {
        if (from.id().equals(to.id())) {
            return new Dispatch(DispatchResult.SAME_SETTLEMENT, 0, 0L, 0L);
        }

        // Both ends must have a caravan station: that is the colony's frontage onto the
        // trade network, and NATIONS.md makes it the eligibility rule ("no station, no
        // frontage, no trade"). Resolved ONCE here and threaded through, rather than asked
        // for again at each withdraw, so a station broken mid-shipment cannot make one half
        // of this method see a different store from the other half.
        if (!data.hasStation(from) || !data.hasStation(to)) {
            return new Dispatch(DispatchResult.NO_STATION, 0, 0L, 0L);
        }
        // WHO CARRIES IT, decided BEFORE anything is withdrawn (#7). A train or vessel serving
        // the pair takes it as freight; otherwise a caravan, which needs a sign path. Neither
        // means no shipment at all - there is no straight-line walk any more.
        final boolean byFreight = com.thee.the_e.freight.FreightService.shouldFreight(server, data, from, to);
        final List<BlockPos> route = byFreight ? null : caravanRoute(server, data, from, to);
        if (!byFreight && route == null) {
            return new Dispatch(DispatchResult.NO_ROAD, 0, 0L, 0L);
        }
        final com.thee.the_e.stock.SettlementStock fromStock = data.stock(from);

        int available = Math.min(amount, fromStock.count(item));
        if (available <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }

        long payment = 0L;
        int shipQuantity = available;
        // SAME NATION: FREE (thee 1.45.0). No price, no freight, and so no treasury check --
        // an empire's colonies share goods rather than sell them to each other. The caravan
        // still travels at the ordinary pace; only the bill goes.
        final boolean imperial = com.thee.the_e.market.Economy.freeBetween(data.nations(), from.id(), to.id());
        PricingEngine.Quote quote = imperial ? null : PricingEngine.quote(server, to, item, available,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (quote != null) {
            if (quote.isEmpty()) {
                return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
            }
            shipQuantity = quote.filled();
            payment = Math.round(quote.total());
            if (!OrderBook.priceAllowed(server, data, to, item, quote.averageUnit())) {
                return new Dispatch(DispatchResult.OVER_PRICE_CAP, 0, 0L, 0L);
            }
            // GOODS PLUS FREIGHT, which is what is actually charged below. Checking the goods
            // alone (before thee 1.44.0) let a buyer short of the freight through, and
            // Settlement.addTreasury floors at zero rather than going into debt -- so the
            // unpaid freight was simply never collected while the origin was still paid it on
            // arrival. Coin from nowhere, on the one money path that is meant to be closed.
            long due = payment + (byFreight
                    ? MarketData.config().caravanStaging().freight(payment, distanceBetween(from, to))
                    : roadFreight(data, from, payment, distanceBetween(from, to)));
            if (!to.canPay(due)) {
                return new Dispatch(DispatchResult.BUYER_CANNOT_AFFORD, 0, 0L, due);
            }
            if (com.thee.the_e.mayor.MayorBudget.refuses(server, data, to, due)) {
                return new Dispatch(DispatchResult.MAYOR_BUDGET_SPENT, 0, 0L, due);
            }
        }

        int shipped = fromStock.withdraw(item, shipQuantity);
        if (shipped <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }
        fromStock.markFresh(item, gameTime);
        // Freight is charged to the buyer up front alongside the goods, exactly as the goods
        // payment is, and is held on the job until the origin's caravan completes the haul.
        // A transfer from buyer to hauler, never a mint. None by road from an outpost (#116):
        // the buyer's own crew fetches the load. A train is the players' and is paid as ever.
        long freight = imperial ? 0L : byFreight
                ? MarketData.config().caravanStaging().freight(payment, distanceBetween(from, to))
                : roadFreight(data, from, payment, distanceBetween(from, to));
        to.addTreasury(-(payment + freight));
        com.thee.the_e.stock.StationStats.spent(data, to.id(), payment + freight);
        com.thee.the_e.mayor.MayorBudget.charged(server, data, to, payment + freight);

        // RAIL FREIGHT (thee 1.42.0): when a train serves this pair, or rail is the only link,
        // the goods wait at the origin's platform for a train instead of a caravan forming.
        // Since 1.46.0 the same when a vessel (boat, airship, cart) runs between the two.
        // Everything above - the price, the withdrawal, the buyer's payment - is identical
        // either way; only the carrier differs.
        long travel;
        if (byFreight) {
            com.thee.the_e.freight.FreightService.consign(server, from, to, item, shipped, payment, freight,
                    gameTime);
            travel = travelTicks(from, to);
        } else {
            // The Stable horse is set aside now, when the caravan stages (#7). Its storage was
            // already counted into how much this match may carry (bestMove).
            // From an outpost the horse is the buyer's, and the crew walks out before it walks
            // back (#116).
            final boolean fetch = isOutpost(data, from);
            CaravanJob job = CaravanJob.create(from.id(), to.id(), Optional.empty(), item, shipped,
                    payment, 0L, freight, gameTime, reserveHorse(server, data, hauler(data, from, to)));
            data.addStagingJob(job);
            travel = footTicks(RoadRoute.length(route) * (fetch ? 2.0D : 1.0D));
        }

        TreasuryService.recordTrade(to, payment + freight, gameTime);
        return new Dispatch(DispatchResult.OK, shipped, travel, payment + freight);
    }

    // Relay counterpart of stageDirect: buyer pays goods + fee together exactly as
    // dispatchRelay() does, but the fee is only RESERVED on the job, never credited to the
    // bridge here. Crediting happens in promoteToTransit, when the job actually departs, so a
    // job that expires in staging refunds the fee instead of paying for a route never run.
    public static Dispatch stageRelay(MinecraftServer server, SettlementData data, Settlement bridge,
            Settlement from, Settlement to, Item item, int amount, long gameTime) {
        if (from.id().equals(to.id())) {
            return new Dispatch(DispatchResult.SAME_SETTLEMENT, 0, 0L, 0L);
        }

        // Both ends must have a caravan station: that is the colony's frontage onto the
        // trade network, and NATIONS.md makes it the eligibility rule ("no station, no
        // frontage, no trade"). Resolved ONCE here and threaded through, rather than asked
        // for again at each withdraw, so a station broken mid-shipment cannot make one half
        // of this method see a different store from the other half.
        if (!data.hasStation(from) || !data.hasStation(to)) {
            return new Dispatch(DispatchResult.NO_STATION, 0, 0L, 0L);
        }
        if (caravanRoute(server, data, from, bridge) == null || caravanRoute(server, data, bridge, to) == null) {
            return new Dispatch(DispatchResult.NO_ROAD, 0, 0L, 0L);
        }
        final com.thee.the_e.stock.SettlementStock fromStock = data.stock(from);
        int available = Math.min(amount, fromStock.count(item));
        if (available <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }

        // MONEY SHELVED (#11): free end to end, as in dispatchRelay.
        final boolean free = !com.thee.the_e.market.Economy.enabled();
        PricingEngine.Quote quote = free ? null : PricingEngine.quote(server, to, item, available,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (!free && (quote == null || quote.isEmpty())) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }
        int shipQuantity = free ? available : quote.filled();
        long goodsPayment = free ? 0L : Math.round(quote.total());
        long fee = bridgeToll(data, goodsPayment, bridge, to);
        // Freight is measured over the REAL journey (origin -> true destination), not the first
        // leg, since that is the haul being paid for however it is routed.
        long freight = free ? 0L
                : MarketData.config().caravanStaging().freight(goodsPayment, distanceBetween(from, to));
        long total = goodsPayment + fee + freight;
        if (!to.canPay(total)) {
            return new Dispatch(DispatchResult.BUYER_CANNOT_AFFORD, 0, 0L, total);
        }
        if (com.thee.the_e.mayor.MayorBudget.refuses(server, data, to, total)) {
            return new Dispatch(DispatchResult.MAYOR_BUDGET_SPENT, 0, 0L, total);
        }

        int shipped = fromStock.withdraw(item, shipQuantity);
        if (shipped <= 0) {
            return new Dispatch(DispatchResult.NOTHING_TO_SEND, 0, 0L, 0L);
        }
        fromStock.markFresh(item, gameTime);
        to.addTreasury(-total);
        com.thee.the_e.stock.StationStats.spent(data, to.id(), total);
        com.thee.the_e.mayor.MayorBudget.charged(server, data, to, total);

        CaravanJob job = CaravanJob.create(from.id(), bridge.id(), Optional.of(to.id()), item, shipped,
                goodsPayment, fee, freight, gameTime, reserveHorse(server, data, from));
        data.addStagingJob(job);

        TreasuryService.recordTrade(to, total, gameTime);
        long travel = footTicks(roadLength(server, data, from, bridge));
        return new Dispatch(DispatchResult.OK, shipped, travel, total);
    }

    // Staging phase: provisioning and promotion, ticked at the same fine interval as
    // caravan arrivals (§6.6, staging phase; see tick() above). A job only ever sits here
    // until it is promoted or expires, and nothing here waits on a player.
    private static void tickStaging(MinecraftServer server, SettlementData data, long gameTime) {
        if (data.stagingJobs().isEmpty()) {
            return;
        }
        MarketConfig.CaravanStaging stagingConfig = MarketData.config().caravanStaging();

        List<CaravanJob> ready = new ArrayList<>();
        // Jobs that have sat unprovisioned past the deadlock window and must be unwound.
        // Collected alongside `ready` and drained in the same post-loop pass, for the same
        // reason: both mutate the staging list.
        List<CaravanJob> expired = new ArrayList<>();
        long expiryTicks = Math.round(Math.max(0.0D, stagingConfig.stagingExpiryDays()) * TICKS_PER_DAY);
        // No defensive copy needed here: promotion removal happens in its own pass AFTER
        // this loop finishes, never during it.
        for (CaravanJob job : data.stagingJobs()) {
            int required = provisionsRequired(data, job, stagingConfig);
            if (job.provisioned() < required) {
                // The crew that walks it eats from its own station: the origin's, or the
                // colony's that is fetching the load from an outpost (#116).
                Settlement origin = hauler(data, job);
                if (origin != null) {
                    // Capped to ONE provision per staging check, deliberately not "the
                    // whole shortfall at once" — a well-stocked settlement would otherwise
                    // clear any requirement in a single 20-tick pass, making the staging
                    // phase invisible. This is what turns "required" into an actual window of real
                    // time (required x CHECK_INTERVAL_TICKS at minimum) rather than a gate
                    // that only ever matters for a settlement with zero food at all.
                    int shortfall = Math.min(1, required - job.provisioned());
                    ProvisionsGathered result = gatherProvisions(data, origin, shortfall, gameTime);
                    if (result.total() > 0) {
                        job.addProvisions(result.total());
                        data.setDirty();
                        int provisioned = job.provisioned();
                        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                                "%s: spent %s on provisions (%d/%d)",
                                origin.name(), formatItems(result.spent()), provisioned, required));
                    }
                }
            }
            if (job.provisioned() >= required) {
                ready.add(job);
            } else if (expiryTicks > 0L && gameTime - job.createdTick() > expiryTicks) {
                expired.add(job);
            }
        }

        for (CaravanJob job : ready) {
            promoteToTransit(server, data, job, gameTime);
        }
        for (CaravanJob job : expired) {
            refundJob(server, data, job, "could not gather provisions");
        }
    }

    // Unwinds a staged job that is never going to depart: cargo back to the origin, payment
    // back to the buyer, job gone.
    //
    // Without this a job that cannot provision is IMMORTAL — `removeStagingJob` otherwise has
    // one other caller, promotion — and it holds goods and coin that were
    // both withdrawn at staging time. Observed live before this existed: five jobs frozen for
    // up to 17 in-game days holding 410 items and 22,090 spurs, none of which was in
    // circulation and none of which any settlement could see as available.
    //
    // The refund is asymmetric by job type, and it has to be. A DIRECT job's buyer was charged
    // `payment` (plus freight) only; `courierReward` is zero on a direct job. A RELAY job's
    // buyer was charged `payment + fee` up
    // front, with the fee held on the job (`courierReward`) rather than credited to the bridge
    // — so a relay refund must return both, or the buyer is quietly short the fee for a
    // service nobody ever rendered. Same test `promoteToTransit` uses to decide whether the
    // bridge earns it at all.
    //
    // Provisions already spent are NOT returned. The count is tracked but not which items it
    // came from, so a faithful refund is impossible; the amounts are small (one unit per
    // staging check) and in the deadlock case this exists for, invariably zero.
    private static void refundJob(MinecraftServer server, SettlementData data, CaravanJob job, String why) {
        data.removeStagingJob(job);
        // A leg of a routed sale holds no money and the goods are not the leg origin's: they wait
        // at that colony for another way on (TradeNetwork), and go back to the seller from there.
        if (job.shipmentId().isPresent()) {
            TradeNetwork.legStalled(server, job.shipmentId().get(), job.originId(), job.amount(), why);
            data.setDirty();
            return;
        }

        Settlement origin = data.byId(job.originId());
        Settlement buyer = data.byId(job.trueDestinationId());
        boolean relay = job.finalDestinationId().isPresent();
        // Everything the buyer was charged goes back: goods, freight, and — for a relay — the
        // bridge fee, which is only ever credited once the shipment actually departs.
        long refund = job.payment() + job.freight() + (relay ? job.courierReward() : 0L);

        if (origin != null) {
            // Back into the STATION LEDGER it came out of, not the settlement's own
            // inventory. A refund that put goods somewhere other than where the withdrawal
            // took them from would quietly move stock between two stores every time a job
            // expired.
            int accepted = data.stock(origin).deposit(job.item(), job.amount());
            if (accepted > 0) {
                data.stock(origin).markFresh(job.item(), server.overworld().getGameTime());
            }
            if (accepted < job.amount()) {
                theE.LOGGER.warn("[{}] refunded job {} lost {} item(s): {} is at capacity",
                        theE.MODID, job.id(), job.amount() - accepted, origin.name());
            }
        } else {
            theE.LOGGER.error("[{}] refunded job {} lost {} item(s): origin no longer exists",
                    theE.MODID, job.id(), job.amount());
        }

        // Mirrors returnToOrigin's rule exactly: money withdrawn from a settlement that no
        // longer exists is destroyed with it rather than paid to somebody else.
        if (buyer != null && refund > 0L) {
            buyer.addTreasury(refund);
            com.thee.the_e.stock.StationStats.spent(data, buyer.id(), -refund);
        }
        data.setDirty();

        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                "%s -> %s: job ABANDONED (%s) - %d x %s returned, %s spurs refunded to %s",
                origin == null ? "<gone>" : origin.name(), buyer == null ? "<gone>" : buyer.name(), why,
                job.amount(), BuiltInRegistries.ITEM.getKey(job.item()).getPath(),
                DebugLog.spurs(refund), buyer == null ? "<gone>" : buyer.name()));
    }

    // The food every caravan staged at `originId` still lacks, summed (#22). The station reads
    // this to ask its Couriers for food on the caravans' behalf: before, food reached a station
    // only through a minimum stock the player had set for that exact item, so a colony with a
    // Warehouse full of bread and no bread quota left its caravans staging until they expired.
    public static int provisionShortfall(SettlementData data, UUID originId) {
        if (data.stagingJobs().isEmpty()) {
            return 0;
        }
        final MarketConfig.CaravanStaging config = MarketData.config().caravanStaging();
        int shortfall = 0;
        for (CaravanJob job : data.stagingJobs()) {
            // Asked of whoever's crew will walk the load (#116): a colony fetching from an outpost
            // has its own station ask for the food, and the outpost's shelf is asked for none.
            final Settlement feeder = hauler(data, job);
            if (feeder != null && feeder.id().equals(originId)) {
                shortfall += Math.max(0, provisionsRequired(data, job, config) - job.provisioned());
            }
        }
        return shortfall;
    }

    // How much food a shipment needs before it can depart on its own, scaled by the same
    // distance-based travel time everything else uses - a longer haul needs more
    // provisions, same reasoning as a longer haul already taking longer to arrive.
    // Distance is measured to `destinationId` (the bridge, for a relay job) since that is
    // the actual first leg the job will travel.
    public static int provisionsRequired(SettlementData data, CaravanJob job, MarketConfig.CaravanStaging config) {
        Settlement origin = data.byId(job.originId());
        Settlement destination = data.byId(job.destinationId());
        if (origin == null || destination == null) {
            return 0;
        }
        // Same-nation caravans are provisioned exactly like any other (user, 2026-11-22): the
        // porters still eat on the road. "Free" inside a nation means no money changes hands,
        // nothing more.
        //
        // Quoted for WALKING the sign path (#7), not riding it: the horse is only certain once
        // it is taken at departure, and a bill that assumed one would starve a crew whose horse
        // had wandered off.
        final MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        long travel = server == null ? travelTicks(origin, destination)
                : footTicks(roadLength(server, data, origin, destination));
        return Math.max(1, (int) Math.ceil(travel / (double) config.ticksPerProvision()));
    }

    private record ProvisionsGathered(Map<Item, Integer> spent, int total) {
        static final ProvisionsGathered NONE = new ProvisionsGathered(Map.of(), 0);
    }

    // Pulls up to `shortfall` units of food out of the origin's own stock, across however
    // many food item types it takes to fill it - provisions are a fungible pool, not tied
    // to one specific food, as the deleted villager-supply pass drew whatever was on the
    // shelf rather than demanding one particular item. Reports exactly what was spent
    // (item + amount, per item type) so the debug log can say so precisely.
    private static ProvisionsGathered gatherProvisions(SettlementData data, Settlement origin,
            int shortfall, long gameTime) {
        if (shortfall <= 0) {
            return ProvisionsGathered.NONE;
        }
        // Rations come out of the station ledger, like the cargo does. `contents()` rather
        // than count() because provisions are a fungible pool across every edible the origin
        // happens to hold — "which foods do you have" is not a question count(item) answers,
        // and this is the only caller that needs it.
        final com.thee.the_e.stock.SettlementStock stock = data.stock(origin);
        Map<Item, Integer> spent = new LinkedHashMap<>();
        int gathered = 0;
        for (Map.Entry<Item, Integer> entry : Map.copyOf(stock.contents()).entrySet()) {
            if (gathered >= shortfall) {
                break;
            }
            Item item = entry.getKey();
            if (!isProvision(item)) {
                continue;
            }
            int take = Math.min(shortfall - gathered, entry.getValue());
            int withdrawn = stock.withdraw(item, take);
            if (withdrawn > 0) {
                stock.markFresh(item, gameTime);
                gathered += withdrawn;
                spent.merge(item, withdrawn, Integer::sum);
            }
        }
        return new ProvisionsGathered(spent, gathered);
    }

    // "3 x wheat, 1 x bread" - used wherever a debug line needs to name exactly what was
    // spent rather than just a count.
    private static String formatItems(Map<Item, Integer> items) {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<Item, Integer> entry : items.entrySet()) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(entry.getValue()).append(" x ")
                    .append(BuiltInRegistries.ITEM.getKey(entry.getKey()).getPath());
        }
        return text.toString();
    }

    // A fully-provisioned job becomes a real Caravan - this is the ONLY place a relay job's
    // fee is credited to the bridge, deferred from stageRelay so that a job which expires in
    // staging refunds the fee rather than paying for a route nobody ran.
    private static void promoteToTransit(MinecraftServer server, SettlementData data, CaravanJob job, long gameTime) {
        data.removeStagingJob(job);
        Settlement origin = data.byId(job.originId());
        Settlement destination = data.byId(job.destinationId());
        // A colony at either end gone while the job was staging - an outpost its owner broke,
        // most often. Up to 1.72.0 the goods were dropped or shelved at the leg's origin and
        // the money never came back: a leg of a routed sale was never reported to its Shipment,
        // so the sale sat "coming" for good with the buyer's payment held; a relay whose bridge
        // went refunded nobody.
        if (job.shipmentId().isPresent() && (origin == null || destination == null)) {
            if (origin == null) {
                // The goods were at the colony that is gone: lost, and the buyer refunded.
                TradeNetwork.lost(server, job.shipmentId().get(), job.amount(), "the colony it left from is gone");
            } else {
                // They wait where they are for another way on, as any stalled leg does.
                TradeNetwork.legStalled(server, job.shipmentId().get(), origin.id(), job.amount(),
                        "the next stop is gone");
            }
            data.setDirty();
            return;
        }
        if (origin == null || destination == null) {
            // Goods back to the origin's shelf if it is still there, everything the buyer was
            // charged back to the buyer if it is (refundJob, the same as a job that expires).
            refundJob(server, data, job, origin == null ? "origin gone" : "destination gone");
            return;
        }

        // The match that justified this job was made when it was STAGED, which may have been
        // days ago. Destinations roll over their projects, so a job can arrive at promotion
        // shipping something the buyer no longer has any use for — observed live: 299
        // raw_copper bound for a settlement whose project had since changed, while three other
        // settlements sat a combined 729 units short of exactly that item. Re-check against
        // the TRUE destination (never the bridge) and refund rather than move goods nobody
        // wants; the next scan is free to re-match them somewhere they help.
        // A LEG OF A ROUTED SALE (1.50.0, #32) answers to its Shipment, not to this test: the
        // colony it leaves from never wanted the goods, and the buyer's want was checked when the
        // sale was made. If the road onward is gone the goods wait here for another way on.
        if (job.shipmentId().isPresent()) {
            final List<BlockPos> legRoute = caravanRoute(server, data, origin, destination);
            if (legRoute == null) {
                TradeNetwork.legStalled(server, job.shipmentId().get(), origin.id(), job.amount(), "no road any more");
                return;
            }
            // A leg that starts at an outpost is fetched by the colony it is going to (#116): its
            // crew walks out and back, and is home when the goods arrive.
            final boolean fetchLeg = isOutpost(data, origin);
            Caravan leg = depart(server, data, origin.id(), destination.id(), origin, destination,
                    Map.of(job.item(), job.amount()), 0L, Optional.empty(), gameTime, fetchLeg,
                    fetchLeg ? outAndBack(legRoute) : legRoute,
                    takeHorse(server, data, hauler(data, origin, destination), job.mountId()), job.shipmentId());
            data.addCaravan(leg);
            return;
        }

        Settlement trueDestination = data.byId(job.trueDestinationId());
        // Same-nation jobs are exempt: part of what ImperialSupply sends is to fill a station's
        // minimum stock, which this colony-request test cannot see, and the supply pass already
        // counts a staged job as on its way, so it never over-sends to begin with.
        final boolean imperial = trueDestination != null && com.thee.the_e.market.Economy.freeBetween(
                data.nations(), job.originId(), job.trueDestinationId());
        if (trueDestination == null
                || (!imperial && !stillWanted(server, origin, trueDestination, job.item()))) {
            refundJob(server, data, job, "destination no longer needs it");
            return;
        }

        // The road may have been cut while the job sat packing. No road, no caravan (#7): the
        // shipment unwinds exactly like one that could not provision.
        final List<BlockPos> route = caravanRoute(server, data, origin, destination);
        if (route == null) {
            refundJob(server, data, job, "no road any more");
            return;
        }

        // The origin ran the haul, so it collects the freight charge along with the goods
        // payment.
        // Fetched from an outpost (#116): the destination's crew, out and back, home on arrival.
        // Not a relay's first leg, which the operator's command alone still makes.
        final boolean fetch = job.finalDestinationId().isEmpty() && isOutpost(data, origin);
        Caravan caravan = depart(server, data, job.originId(), job.destinationId(), origin, destination,
                Map.of(job.item(), job.amount()), job.payment() + job.freight(),
                job.finalDestinationId(), gameTime, fetch, fetch ? outAndBack(route) : route,
                takeHorse(server, data, fetch ? destination : origin, job.mountId()));
        long travel = caravan.arrivesTick() - gameTime;
        data.addCaravan(caravan);

        boolean feeCredited = job.finalDestinationId().isPresent() && job.courierReward() > 0L;
        if (feeCredited) {
            destination.addTreasury(job.courierReward());
            com.thee.the_e.stock.StationStats.earned(data, destination.id(), job.courierReward());
            TreasuryService.recordTrade(destination, job.courierReward(), gameTime);
        }

        final String riding = caravan.mount().map(m -> " riding " + m.name()).orElse(" on foot");
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                "%s -> %s: departed%s with %d x %s, arriving in %s%s",
                origin.name(), destination.name(), riding, job.amount(),
                BuiltInRegistries.ITEM.getKey(job.item()).getPath(), DebugLog.ticksAsTime(travel),
                feeCredited ? String.format(Locale.ROOT, " (%s +%s spurs relay fee)",
                        destination.name(), DebugLog.spurs(job.courierReward())) : ""));
    }

    // Called on the server tick. Unloads any caravan that has arrived.
    public static void tick(MinecraftServer server) {
        long gameTime = server.overworld().getGameTime();
        if (gameTime % CHECK_INTERVAL_TICKS != 0L) {
            return;
        }

        SettlementData data = SettlementData.get(server);

        // Arrivals first, so a load that lands this tick is on the shelf before the scan
        // decides what is short — otherwise a hub keeps ordering something already at
        // its gates.
        if (!data.caravans().isEmpty()) {
            List<Caravan> finished = new ArrayList<>();
            for (Caravan caravan : List.copyOf(data.caravans())) {
                // BEFORE the arrival test, deliberately. A server that was down past
                // both ticks must still resolve the loss rather than quietly deliver a
                // caravan that was never going to make it.
                if (caravan.hasFailed(gameTime)) {
                    resolveLoss(server, data, caravan, gameTime, "waylaid en route");
                    finished.add(caravan);
                    continue;
                }
                if (!caravan.hasArrived(gameTime)) {
                    continue;
                }
                if (unload(server, data, caravan, gameTime)) {
                    finished.add(caravan);
                }
            }
            finished.forEach(data::removeCaravan);
        }

        // Staging runs at the same fine-grained interval as arrivals, not the coarser
        // scan interval below — expiry countdowns and provisioning trickle should feel
        // responsive rather than snapping to the scan cadence.
        tickStaging(server, data, gameTime);

        // Same-nation supply: free caravans, staged as soon as a sister colony has the goods
        // rather than on the trade scan's five-minute cadence (thee 1.45.0). They still
        // travel at the ordinary pace.
        if (gameTime % ImperialSupply.INTERVAL_TICKS == 0L) {
            // Player orders, every 30 s, before the supply pass applies their errands (1.51.1).
            if (com.thee.the_e.market.Economy.enabled() && gameTime % OrderBook.INTERVAL_TICKS == 0L) {
                OrderBook.tick(server, data, gameTime);
            }
            ImperialSupply.tick(server, data, gameTime);
            // Goods of routed sales held at a colony with no way onward (1.50.0, #32).
            TradeNetwork.tick(server, data, gameTime);
        }

        // NOT inside the "are there caravans?" check above. That early return used to guard
        // this whole method, which would have made the scan unreachable in exactly the state
        // it exists to fix: no caravans in flight means no caravans are ever started, so the
        // first one can never happen and the system is permanently dead.
        //
        // MONEY SHELVED (#11): the paid scans stand down entirely. Every pair is free, which is
        // exactly the set they skip, and ImperialSupply above now covers every linked colony.
        MarketConfig.Caravans config = MarketData.config().caravans();
        if (com.thee.the_e.market.Economy.enabled()
                && config.scanIntervalTicks() > 0 && gameTime % config.scanIntervalTicks() == 0L) {
            // Before the scan, so a colony that has just built its first station can pay for its
            // first import in the same pass (1.50.0, #32).
            com.thee.the_e.market.Economy.grantFounders(server, data);
            TradeNetworkData.get(server).pruneWaiting(gameTime);
            // The scan covers every colony the network reaches, neighbours and beyond (1.50.0,
            // #32), so the separate one-bridge relay scan (1.19.0) is gone. Relay caravans
            // already on the road when a world updates still finish through forwardRelay.
            scanForTrades(server, data, config, gameTime);
        }
    }

    // Look for a settlement that is short of something another one has spare, and put a
    // caravan on the road (§6.6).
    //
    // **This is what was missing.** `dispatch` existed but nothing ever called it outside
    // the operator command, so caravans were, in practice, a feature that never happened:
    // two settlements could sit within sight of each other for days, one stalled for want
    // of logs and the other sitting on hundreds, and neither would ever trade.
    //
    // The Township is the one that ACTS, per §6.6's tier gate, but it acts in both
    // directions — it pulls in what it lacks and pushes out what it has spare. Restricting
    // it to pulling would leave a Township unable to serve as the distribution hub the
    // hub-and-spoke shape in §6.1 expects it to be.
    //
    // One caravan per Township per scan, deliberately. The point is a steady trickle of
    // trade that makes routes legible, not a burst that empties a warehouse in one tick,
    // and the biggest imbalance is always picked first so the trickle goes where it helps.
    private static void scanForTrades(MinecraftServer server, SettlementData data,
            MarketConfig.Caravans config, long gameTime) {
        // ONLY SETTLEMENTS WITH A CARAVAN STATION ARE IN THE SCAN AT ALL.
        //
        // Filtered here, once, rather than refused at dispatch: a stationless settlement
        // would otherwise be picked as the best match on paper, be refused with NO_STATION,
        // get added to `refused`, and burn one of the pass's refusal budget every scan — so
        // a colony with no station would actively crowd out trade between colonies that have
        // one. This is NATIONS.md's eligibility rule ("no station, no frontage, no trade")
        // applied where eligibility is actually decided.
        List<Settlement> all = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            if (data.hasStation(settlement)) {
                all.add(settlement);
            }
        }
        for (Settlement hub : all) {
            // The hub's TOWN HALL LEVEL, which is what bounds how much it can move per
            // shipment now that tier is gone. Level 0 — no colony, or no town hall built —
            // ships nothing, which is the same "cannot act" the old `reach <= 0` meant.
            String tier = com.thee.the_e.colony.ColonyLevel.key(server, hub);
            if (config.maxLoadFor(tier) <= 0) {
                continue;
            }

            // Hunger, announced on change only — a starving colony is the commonest cause of
            // "why is that town buying bread at six times the price".
            String foodStatus = com.thee.the_e.market.Famine.status(server, hub);
            DebugLog.logOnChange(server, DebugLog.Channel.CARAVAN, hub.id() + ":food", foodStatus,
                    () -> hub.name() + " food " + foodStatus + " - "
                            + com.thee.the_e.market.Famine.describe(server, hub));

            // As many shipments as there are worthwhile matches. The match is recomputed
            // each pass, because dispatching moves stock and the second-best route on paper
            // may not be second-best once the first has left. This terminates on its own:
            // every dispatch consumes the surplus that justified it, so matches run out.
            // MAX_DISPATCH_PASSES is a guard against a bad config (a zero `min_load` would
            // otherwise let vanishing loads qualify forever), not a gameplay limit.
            int sent = 0;
            // Matches this hub has already been refused this scan, so the pass below cannot
            // keep re-picking the same losing candidate. Keyed on the whole triple rather
            // than on the pair: a buyer that cannot afford one item may well afford another.
            java.util.Set<String> refused = new java.util.HashSet<>();
            int refusals = 0;
            for (int attempt = 0; attempt < MAX_DISPATCH_PASSES; attempt++) {
                Match best = null;
                // EVERY COLONY THE NETWORK REACHES (1.50.0, #32), not just this hub's neighbours.
                // TradeNetwork's edges are exactly the old test (something can carry goods
                // between the two right now), so a neighbour is still a match and so is anybody
                // those neighbours lead to.
                for (Settlement other : TradeNetwork.reachable(server, data, hub)) {
                    if (other.id().equals(hub.id()) || !data.hasStation(other)) {
                        continue;
                    }
                    // Colonies of one nation supply each other free through ImperialSupply,
                    // which runs far more often than this scan. Matching them here as well would
                    // bill them for what their empire gives away.
                    if (com.thee.the_e.market.Economy.freeBetween(data.nations(), hub.id(), other.id())) {
                        continue;
                    }
                    best = better(best, bestMove(server, config, tier, other, hub, refused));  // import
                    best = better(best, bestMove(server, config, tier, hub, other, refused));  // export
                }
                if (best == null) {
                    break;
                }
                Match match = best;
                // Neighbours trade direct, exactly as before; anyone further goes over the network
                // as a Shipment, through the colonies between (TradeNetwork).
                final List<Settlement> path = TradeNetwork.path(server, data, match.from(), match.to());
                Dispatch result = path == null
                        ? new Dispatch(DispatchResult.NO_ROAD, 0, 0L, 0L)
                        : path.size() <= 2
                                ? stageDirect(server, data, hub, match.from(), match.to(), match.item(),
                                        match.amount(), gameTime)
                                : TradeNetwork.stageRouted(server, data, path, match.item(), match.amount(),
                                        gameTime);
                if (!result.ok()) {
                    DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                            "%s -> %s refused (%s): %s",
                            match.from().name(), match.to().name(), result.result(),
                            result.result() == DispatchResult.BUYER_CANNOT_AFFORD
                                    ? match.to().name() + " needs "
                                            + DebugLog.spurs(result.payment()) + " spurs"
                                    : "nothing shippable"));
                    refused.add(matchKey(match));
                    if (++refusals >= MAX_ATTEMPTS_PER_PASS) {
                        break;
                    }
                    continue;
                }
                sent++;
                // The order has gone: the next small order for this starts its own wait.
                TradeNetworkData.get(server).clearWaiting(match.to().id(), match.item());
                DebugLog.clearChange(DebugLog.Channel.CARAVAN, hub.id().toString());
                final String via = path.size() > 2 ? " via " + (path.size() - 2) + " colonies" : "";
                DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                        "%s -> %s%s: %d x %s for %s spurs, %d blocks, staging, ~%s once provisioned",
                        match.from().name(), match.to().name(), via, result.shipped(),
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(match.item()).getPath(),
                        DebugLog.spurs(result.payment()),
                        distanceBetween(match.from(), match.to()),
                        DebugLog.ticksAsTime(result.travelTicks())));
            }

            if (sent == 0) {
                DebugLog.logOnChange(server, DebugLog.Channel.CARAVAN, hub.id().toString(), "idle",
                        () -> hub.name() + " (town hall " + tier
                                + "): no trade found - nothing it is linked to by road or rail "
                                + "has a surplus it needs, "
                                + "or the match was under the " + config.minLoad() + " minimum load");
            }
        }
    }

    private record Match(Settlement from, Settlement to, Item item, int amount, double score) {
    }

    private static Match better(Match current, Match candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.score() > current.score() ? candidate : current;
    }

    // The single most worthwhile load `from` could send `to`, or null if there is none.
    //
    // Only goods the SOURCE actually holds are considered, so this is O(stock) rather than
    // O(price table) — and a settlement's warehouse is a few dozen entries at most.
    @Nullable
    private static Match bestMove(MinecraftServer server, MarketConfig.Caravans config,
            String initiatorTier, Settlement from, Settlement to) {
        return bestMove(server, config, initiatorTier, from, to, java.util.Set.of());
    }

    // Identity of one candidate shipment, for the refusal set in scanForTrades. The ITEM is
    // part of it on purpose: a buyer that cannot pay for a consignment of iron may still
    // afford a crate of cobblestone, and excluding the whole pair would throw that away.
    private static String matchKey(Match match) {
        return match.from().id() + ">" + match.to().id() + ">"
                + BuiltInRegistries.ITEM.getKey(match.item());
    }

    // `excluded` holds matchKey()s this hub has already been refused during this scan. Empty
    // for every caller but the direct scan.
    @Nullable
    private static Match bestMove(MinecraftServer server, MarketConfig.Caravans config,
            String initiatorTier, Settlement from, Settlement to, java.util.Set<String> excluded) {
        return bestMove(server, config, initiatorTier, from, to, excluded, -1);
    }

    // `mountRoom` is the room on a horse that is already here (a return leg's), or -1 to look
    // in `from`'s Stable for one.
    @Nullable
    private static Match bestMove(MinecraftServer server, MarketConfig.Caravans config,
            String initiatorTier, Settlement from, Settlement to, java.util.Set<String> excluded,
            int mountRoom) {
        Match best = null;
        // Long-haul consignments (built 2026-08-21): past `bulk_min_distance` this pair may
        // move a multiple of the ordinary per-tier load, so a distant route is worth a hauler
        // rather than the same trickle a neighbouring pair gets. Still bounded by the origin's
        // surplus and the destination's deficit, so this raises a ceiling and never invents
        // demand — a settlement with nothing spare ships nothing however far the buyer is.
        int routeDistance = distanceBetween(from, to);
        int loadCap = config.maxLoadFor(initiatorTier, routeDistance);
        // A horse from the seller's Stable carries more on top: its bags and its cart (#7).
        // Only when this would go by caravan; a train's hold is not a horse's.
        final SettlementData routeData = SettlementData.get(server);
        if (loadCap > 0 && mountRoom >= 0) {
            loadCap += mountRoom;
        } else if (loadCap > 0 && !com.thee.the_e.freight.FreightService.shouldFreight(server, routeData, from, to)) {
            // The horse of whoever walks it: the buyer's, for a load fetched from an outpost (#116).
            loadCap += mountCapacity(server, routeData, hauler(routeData, from, to));
        }
        for (Map.Entry<Item, Integer> entry
                : SettlementData.get(server).stock(from).contents().entrySet()) {
            Item item = entry.getKey();
            int spare = surplus(server, config, from, item);
            if (spare <= 0) {
                continue;
            }
            // WHAT THE DESTINATION'S COLONY IS ACTUALLY ASKING FOR (thee 1.44.0). Was
            // billDeficit, a rate target built from the same requests divided by a window and
            // multiplied back up by target_days and deficit_factor -- which over-ordered by an
            // eighth on every request, added an import want for anything the buyer itself
            // exported (its own outflow fed its own `adequate`), and could not see a small
            // request at all (below). The colony's open requests ARE the order; Builders,
            // cooks and the Warehouse all raise them the same way, so stone bricks for a
            // stalled build and bread for a hungry colony reach here by one road.
            int wanted = colonyDeficit(server, to, item);
            if (wanted <= 0) {
                // Nothing wanted (or all of it already coming): a small order's wait ends here, so
                // a want that comes back later waits its own day rather than inheriting this one.
                TradeNetworkData.get(server).clearWaiting(to.id(), item);
                continue;
            }
            int amount = Math.min(Math.min(spare, wanted), loadCap);
            // The minimum load stops a wagon rolling out for three bricks, but never above
            // what was asked for: a Builder short ten stone bricks is a whole order, and
            // effectiveMinLoad's rate maths used to put the floor above it (10 requested ->
            // floor 11), so a small request could never be filled by anybody.
            if (amount <= 0) {
                continue;
            }
            // A FULL LOAD OR A DAY'S WAIT (1.50.0, #32). Up to 1.49.0 the floor was
            // min(min_load, wanted), so a request for one carrot shipped one carrot, and the user's
            // report was exactly that. Now a load under min_load (64) leaves only once the
            // buyer has wanted this item for small_order_wait_ticks (a game day). Meanwhile its
            // requests pile up into one bigger order, and a colony that really needs one
            // cobblestone still gets it. Not applied to a crew walking home (mountRoom >= 0): it
            // is going anyway, and a few goods on its back cost no extra trip.
            // A player's order was placed on purpose for that amount: no wait (1.51.1).
            // Nor a luxury (#104): a colony only ever wants a handful.
            if (amount < config.minLoad() && mountRoom < 0
                    && !com.thee.the_e.stock.Luxuries.is(item)
                    && !OrderBook.hasOrder(SettlementData.get(server), to, item)) {
                final long now = server.overworld().getGameTime();
                final long since = TradeNetworkData.get(server).waitingSince(to.id(), item, now);
                if (now - since < config.smallOrderWaitTicks()) {
                    continue;
                }
            }
            // Score by how badly the destination wants it, so an unmet request outranks
            // topping up a shelf that is merely below par.
            double score = (double) wanted / Math.max(1.0D, adequate(server, to, item));
            Match candidate = new Match(from, to, item, amount, score);
            if (!excluded.isEmpty() && excluded.contains(matchKey(candidate))) {
                continue;
            }
            if (best == null || score > best.score()) {
                best = candidate;
            }
        }
        return best;
    }

    // Item 5 (second patch, reported from play — "supply never catches up, especially for
    // rare goods"). This used to share PricingEngine.demandPerDay verbatim, which ADDS a
    // flat baseline (15/day, ECONOMY_DESIGN.md §6.3a) to every item so an off-bill good
    // still prices sensibly instead of reading as worthless. That baseline is exactly right
    // for pricing display, but reused here it was a real bug: for a Township project
    // drawing diamonds at 0.4/day, demandPerDay came out to ~15.4 — the tiny real signal
    // completely swamped by the flat floor — which made "adequate" ~46 regardless of
    // whether the item was cobblestone or a diamond. `surplusFactor` (1.5) then meant a
    // settlement needed to be sitting on 67+ diamonds before ANY counted as spare, which a
    // rare/expensive good essentially never accumulates — so the shipment that would have
    // relieved a starved project never even looked like a candidate at the SOURCE, no
    // matter how large `minLoad` was tuned. This is caravan-specific demand: project
    // consumption plus caravan outflow, no baseline. PricingEngine's own copy (still used
    // for display and pricing) is untouched.
    private static double adequate(MinecraftServer server, Settlement settlement, Item item) {
        return adequate(server, settlement, item, 1.0D);
    }

    // `bulk` scales the REAL demand, and it must be applied before the floor below — not
    // after. Multiplying the finished figure instead multiplies the floor too, which turns
    // "this settlement has no demand for that at all" (realDemand 0, adequate floored to 1,
    // deficit 0.75, truncating to zero) into a phantom shortfall of `0.75 x bulk`. At a bulk
    // of 4 that is 3, which clears `effectiveMinLoad` for a zero-demand good, and every
    // distant pair starts trading three of everything they own. Observed exactly once, in
    // testing: 128 staged jobs appeared in two scans, almost all of them "3 x <item>".
    //
    // Scaling realDemand first keeps a good nobody wants at realDemand 0 however long the
    // route is, while a genuine bill line (say 100/day) scales cleanly to a consignment.
    private static double adequate(MinecraftServer server, Settlement settlement, Item item, double bulk) {
        MarketConfig.Defaults defaults = MarketData.config().defaults();
        // Was the simulated project's draw plus outflow. The project is gone; the colony's
        // own request rate is the honest version of the same number.
        double realDemand = com.thee.the_e.colony.ColonyDemand.perDay(server, settlement, item)
                + SettlementData.get(server).outflowPerDay(settlement.id(), item, defaults.outflowWindowDays());
        return Math.max(1.0D, realDemand * Math.max(1.0D, bulk) * defaults.targetDays());
    }

    // How much larger a consignment this route justifies. 1.0 for anything inside
    // `bulk_min_distance`.
    private static double bulkFactor(MarketConfig.Caravans config, int distance) {
        return config.bulkMinDistance() > 0 && distance >= config.bulkMinDistance()
                ? Math.max(1.0D, config.bulkLoadMultiplier())
                : 1.0D;
    }

    // Second half of the same fix: even with the baseline stripped above, a rare good's
    // "adequate" can still land under the flat `minLoad` (32, sized for bulk goods like ore
    // and logs) — a project drawing 0.4 diamonds/day gives an adequate figure around 1-2,
    // and 32 would still block a match that small from ever counting as worth a trip.
    //
    // Scaled by `deficitFactor`, not the raw adequate figure, and FLOORED rather than
    // ceiled — deliberately, both of them. `deficit()` below can only ever produce up to
    // `adequate * deficitFactor` (its maximum, when stock is zero); capping at the raw
    // adequate figure instead would set a floor deficit() can just barely touch at its own
    // theoretical ceiling and never actually clear, silently reintroducing the exact block
    // this fix exists to remove — a settlement sitting at zero stock of a rare good, the
    // single most urgent case, would still never qualify. Flooring keeps this at or below
    // what a genuinely empty-handed destination can show, computed from the identical
    // adequate() call deficit() itself uses, so the two agree exactly rather than by luck.
    private static int effectiveMinLoad(MinecraftServer server, MarketConfig.Caravans config,
            Settlement to, Item item, int distance) {
        double cap = Math.max(1.0D,
                adequate(server, to, item, bulkFactor(config, distance)) * config.deficitFactor());
        return Math.min(config.minLoad(), (int) cap);
    }

    // What this settlement will sell: the goods its station holds UNDER AN EXPORT QUOTA, and
    // all of them (thee 1.44.0).
    //
    // The station ledger is goods the colony set aside to ship -- the player named the item
    // and the quantity in the export manifest, and Couriers fetched them out of the Warehouse
    // for exactly that. Holding any of it back is second-guessing a decision the player made.
    // The old figure, `held - adequate x surplus_factor`, did exactly that, and worse: it
    // counted this settlement's own OUTFLOW in `adequate`, so every load it shipped raised
    // the bar for the next one. A station keeping 64 stone bricks could ship once and then
    // needed ~140 on the shelf before it counted as having any to spare.
    //
    // Capped AT THE QUOTA, because what sits above it is not for sale. Goods over quota --
    // or with no quota at all -- are imports and surplus on their way to the colony's
    // Warehouse (StationService.handOff). Counting them would have a colony re-export the
    // stone bricks it imported a minute ago for its own Builder.
    //
    // No food reserve, for the reason given since 1.41.0: the ledger is separate from the
    // warehouse citizens eat from, so exporting it cannot starve anyone.
    private static int surplus(MinecraftServer server, MarketConfig.Caravans config,
            Settlement settlement, Item item) {
        final SettlementData data = SettlementData.get(server);
        final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return 0;
        }
        // exportTarget, not quota (1.50.0, #32): automatic exports are for sale too.
        return Math.max(0, Math.min(data.stock(settlement).count(item), ledger.exportTarget(item)));
    }

    // Does this settlement still have a real shortfall of this item? The same question
    // `deficit()` answers for the scan, asked again at promotion time.
    //
    // Called only AFTER the job has been removed from staging, which matters: `inboundCargo`
    // counts staged jobs as committed, so asking this while the job was still listed would
    // have it count its own cargo against its own justification and always report "not
    // wanted". Every caller is downstream of `removeStagingJob` for exactly that reason.
    private static boolean stillWanted(MinecraftServer server, Settlement origin, Settlement destination,
            Item item) {
        // Measured over the same route the match was made on, so a long-haul consignment is
        // re-validated against the same bulk-scaled shortfall that justified it rather than
        // against a local-trade one it could never clear.
        return deficit(server, MarketData.config().caravans(), destination, item,
                distanceBetween(origin, destination)) > 0;
    }

    // ------------------------------------------------------------------------------------
    // THE DOORSTEP TRADE — what a settlement wants and what it has spare, at distance zero.
    //
    // The deleted Trading Hall counter traded with the settlement
    // they stand in, and the operator's instruction was explicit: decide those trades "just
    // like how settlements decide on caravan trades". These two methods are that reuse, and
    // they exist so the hall path CANNOT drift into a second opinion about what a settlement
    // needs. Every rule below is inherited rather than restated:
    //
    //   - `billDeficit` already nets off `inboundCargo`, so a hall will not re-buy something
    //     a caravan is already hauling in.
    //   - both already clamp to remaining capacity.
    //
    // Two deliberate differences from a caravan, both because a hall is not a JOURNEY:
    //
    //   - `distance` is 0, so `bulkFactor` is 1. A hall is standing in the village; there is
    //     no rare-supplier argument for ordering by the pallet.
    //   - `minLoad` is NOT applied by the caller. That floor exists to stop a wagon rolling
    //     500 blocks for three bricks; the goods at a hall are already there, and applying it
    //     would permanently exclude exactly the low-volume manufactured goods a factory
    //     hookup is most interesting for.
    //
    // `score` is on the same scale bestMove uses, so hall lines rank against each other the
    // way caravan matches do — a stalled project bill outranks topping up a shelf.
    public record Appetite(int amount, double score) {
        public static final Appetite NONE = new Appetite(0, 0.0D);

        public boolean any() {
            return amount > 0;
        }
    }

    // How much of `item` this settlement would take in over its own counter, and how badly.
    public static Appetite doorstepDemand(MinecraftServer server, Settlement settlement, Item item) {
        MarketConfig.Caravans config = MarketData.config().caravans();
        int wanted = billDeficit(server, config, settlement, item, 0);
        if (wanted <= 0) {
            return Appetite.NONE;
        }
        double score = (double) wanted / Math.max(1.0D, adequate(server, settlement, item));
        return new Appetite(wanted, score);
    }

    // How much of `item` this settlement would part with over its own counter, and how
    // eagerly. Scored as a RATIO of what it holds spare to what it actually uses, not as a
    // raw count: scoring by count alone would have a town shed cobblestone forever while its
    // genuinely surplus terracotta — the thing the village-theming pass exists to route
    // outward — never reached the front of the queue.
    //
    // CURRENTLY UNUSED, AND KEPT ON PURPOSE. Its one caller was the Trading Hall's sell leg,
    // cut 2026-08-22, and the hall itself was deleted 2026-11-19. This is the
    // hook that leg would need back, and the ratio-scoring argument above is the part that
    // took a live run to get right — deleting it would throw that away to save nine lines.
    // Do not "tidy" it, and do not wire a sell leg back up without being asked.
    public static Appetite doorstepSurplus(MinecraftServer server, Settlement settlement, Item item) {
        MarketConfig.Caravans config = MarketData.config().caravans();
        int spare = surplus(server, config, settlement, item);
        if (spare <= 0) {
            return Appetite.NONE;
        }
        return new Appetite(spare, spare / Math.max(1.0D, adequate(server, settlement, item)));
    }

    // ------------------------------------------------------------------------------------
    // THE MERCHANT LEG — a settlement buying goods it does not need, because somewhere it
    // can reach does.
    //
    // THE GAP THIS CLOSES. `bestMove` only ever considers goods the SOURCE ALREADY HOLDS
    // (`from.inventory()`), and a Mechanical Broker only sells a settlement what that
    // settlement's own bill or larder is short of. So a player factory stocking a Broker with
    // ten thousand lanterns, one block from a Township that needs none of them, was invisible
    // to a Township across the map whose project wanted thousands: the goods never entered
    // anybody's warehouse, so no match could ever see them. This is the missing step — the
    // local settlement buys them as a MERCHANT, and the ordinary export scan then does what
    // it has always done. No new shipping code exists. `surplus()` reads
    // `count - adequate x 1.5`, and for a good the merchant does not itself consume
    // `adequate` floors at 1, so almost the entire purchase is exportable on the next scan.
    //
    // WHY THIS IS THE ONE PLACE A SETTLEMENT SPENDS ON A BET. Everywhere else a settlement
    // buys because it is short of something. Here it buys because someone else is, which
    // means the money can genuinely be lost — the buyer's project can complete while the
    // caravan is still loading. Three bounds exist for that, all datapack knobs
    // (MarketConfig.Caravans):
    //
    //   - `merchant_tiers` — Town and Township only, by default. These are the tiers with the
    //     treasury and the consignment size to run a trading business, and it keeps the
    //     hub-and-spoke shape the rest of the design assumes. An empty list turns the whole
    //     mechanic off without touching code.
    //   - `merchant_reserve_fraction` — the share of treasury never put at risk. A town
    //     trades hard while it is rich and stops speculating when it is not, so a run of
    //     resales that fall through cannot hollow out the treasury that pays for everything
    //     else it does.
    //   - `merchant_min_margin` — how much better than cost the resale has to look. A thin
    //     margin is a bad bet even when it is technically positive, and barely-profitable
    //     churn still eats a caravan slot and moves prices at both ends.
    //
    // AND THE BOUNDS IT INHERITS RATHER THAN RESTATES, which are the ones doing most of the
    // work: the buyer's `deficit()` is finite and already nets off `inboundCargo`, so goods
    // already on the road cannot justify buying the same order twice; `remainingCapacity`
    // clamps both ends; and the merchant's own `surplus()` is netted off, so a settlement
    // that could already fill the order out of stock does not buy a second copy of it.
    public record Resale(int amount, double margin, String buyer) {
        public static final Resale NONE = new Resale(0, 0.0D, "");

        public boolean any() {
            return amount > 0;
        }
    }

    // How much of `item` this settlement would buy purely to resell, and to whom.
    //
    // Priced per UNIT on both legs rather than by total, because the two totals are for
    // different quantities: the revenue leg is quoted for the whole load the buyer would
    // receive (including whatever the merchant already has spare), the cost leg only for the
    // shortfall it would actually have to purchase. Comparing those totals would be comparing
    // two different orders.
    public static Resale resaleDemand(MinecraftServer server, Settlement merchant, Item item) {
        MarketConfig.Caravans config = MarketData.config().caravans();
        // RESELLING IS FOR DEVELOPED COLONIES. It used to be a list of tier names
        // ("town", "township"); it is now a minimum TOWN HALL LEVEL, which is the same
        // intent keyed to something the colony earned.
        final int level = com.thee.the_e.colony.ColonyLevel.of(server, merchant);
        if (level < config.merchantMinLevel()) {
            return Resale.NONE;
        }
        String tier = Integer.toString(level);
        // Coins are money, not goods (ECONOMY_DESIGN.md 6.3f) — the same guard
        // the deleted hall counter applied with its goods filter. A settlement
        // buying currency to resell it would mint or burn spurs on every leg.
        if (com.thee.the_e.market.NumismaticsIntegration.isAvailable()
                && com.thee.the_e.market.CoinPurse.isCoin(item)) {
            return Resale.NONE;
        }

        // What the merchant could already put on a wagon without buying anything. Netting
        // this off is what stops it buying a second load to fill an order its own shelves
        // could already cover.
        int onHand = surplus(server, config, merchant, item);
        // Never risk more than the reserve allows. Read once, up front, so every candidate
        // route below is judged against the same budget.
        double reserveFraction = Math.max(0.0D, Math.min(1.0D, config.merchantReserveFraction()));
        long spendable = (long) Math.max(0.0D, merchant.treasury() * (1.0D - reserveFraction));
        if (spendable <= 0L) {
            return Resale.NONE;
        }

        SettlementData data = SettlementData.get(server);
        // The merchant's own frontage. Resolved once, outside the candidate loop: a merchant
        // with no station cannot run a resale at all, and asking per candidate would be a
        // linear scan over every ledger per buyer considered.
        final com.thee.the_e.stock.StockSource merchantStock = data.stock(merchant);
        Resale best = Resale.NONE;
        for (Settlement buyer : data.all()) {
            if (buyer.id().equals(merchant.id())) {
                continue;
            }
            // There has to be a way from the merchant to the buyer. Now that reach is a road
            // rather than a radius, "the merchant's own reach" is not a separate question from
            // the pair's — a connection is symmetric, so the old asymmetry this guard existed
            // to preserve no longer exists to be preserved.
            int distance = distanceBetween(merchant, buyer);
            if (!linkedDirectly(server, data, config, merchant, buyer)) {
                continue;
            }
            int wanted = deficit(server, config, buyer, item, distance);
            if (wanted <= 0) {
                continue;
            }
            int load = Math.min(Math.min(wanted, config.maxLoadFor(tier, distance)),
                    merchantStock.remainingCapacity());
            if (load < effectiveMinLoad(server, config, buyer, item, distance)) {
                continue;
            }
            int toBuy = load - onHand;
            if (toBuy <= 0) {
                continue;
            }

            // What the buyer would pay for the load, WITH its own bill premium — that premium
            // is the whole reason this trade is worth making.
            PricingEngine.Quote revenue = PricingEngine.quote(server, buyer, item, load,
                    PricingEngine.Direction.SELL_TO_SETTLEMENT);
            if (revenue == null || revenue.isEmpty()) {
                continue;
            }
            // What it would cost here, WITHOUT this settlement's own premium — see
            // MarketTransaction.sellAtStandardPrice.
            PricingEngine.Quote cost = PricingEngine.quote(server, merchant, item, toBuy,
                    PricingEngine.Direction.SELL_TO_SETTLEMENT, false);
            if (cost == null || cost.isEmpty()) {
                continue;
            }
            double costPerUnit = cost.averageUnit();
            if (costPerUnit <= 0.0D) {
                continue;
            }
            double margin = revenue.averageUnit() / costPerUnit - 1.0D;
            if (margin < config.merchantMinMargin()) {
                continue;
            }
            // Checked before committing rather than discovered at dispatch: a merchant that
            // buys stock for a buyer who cannot pay for it has simply bought stock.
            long payment = Math.round(revenue.total());
            long freight = MarketData.config().caravanStaging().freight(payment, distance);
            if (!buyer.canPay(payment + freight)) {
                continue;
            }

            // Trim the purchase to the reserve. Approximate, because marginal pricing means
            // the true bill for a smaller order is not a clean fraction of a larger one —
            // MarketTransaction re-prices exactly and refuses anything the treasury genuinely
            // cannot cover, so this only has to stop the ORDER being oversized.
            int affordable = (int) Math.min(toBuy, Math.floor(spendable / costPerUnit));
            if (affordable <= 0) {
                continue;
            }
            if (margin > best.margin()) {
                best = new Resale(affordable, margin, buyer.name());
            }
        }
        return best;
    }

    // The per-shipment ceiling this settlement moves at, by TOWN HALL LEVEL — a level-1
    // counter is a trickle (64) and a level-5 one is a loading bay (512). Same numbers the
    // five tiers carried, moved across one for one.
    public static int doorstepLoadCap(MinecraftServer server, Settlement settlement) {
        return MarketData.config().caravans()
                .maxLoadFor(com.thee.the_e.colony.ColonyLevel.key(server, settlement));
    }

    // Everything this settlement wants of an item: its demand-rate shortfall, or its colony's
    // outstanding requests. The larger of the two, never the sum.
    private static int deficit(MinecraftServer server, MarketConfig.Caravans config,
            Settlement settlement, Item item, int distance) {
        return Math.max(billDeficit(server, config, settlement, item, distance),
                colonyDeficit(server, settlement, item));
    }

    // What the settlement needs because its COLONY cannot supply it — the unmet Minecolonies
    // requests its Builders and Warehouse are actually asking for.
    //
    // This is the ordering half of publishing colony demand; PricingEngine.demandPerDay is the
    // pricing half. Without it a colony's shortage would move the price and no caravan would
    // ever act on it: a real drain with no matching want.
    //
    // MAXED WITH billDeficit, NOT SUMMED: both answer "how much of this should arrive" from
    // different angles, and a project bill
    // short of 200 stone while the colony also asks for 200 stone is one shortage seen twice,
    // not four hundred stone of want.
    //
    // Clamped by what there is room to receive and by what is already on the road, exactly as
    // billDeficit is — ordering against stock that has been paid for and is coming is how one
    // shortage becomes five shipments.
    //
    // EVERY KIND OF REQUEST, MATCHED BY ITS OWN TEST (thee 1.45.0). Was the first-item map,
    // which only ever saw concrete requests and credited each to the first item it listed, so
    // a colony asking for food, fuel, a tool or "any planks" could not be supplied at all, or
    // only with one arbitrary item. Now each open Want that this item satisfies contributes
    // what is left of it after everything already coming that ALSO satisfies it -- netting
    // across items, so oak planks on the road stop spruce planks being ordered for the same
    // request.
    static int colonyDeficit(MinecraftServer server, Settlement settlement, Item item) {
        final List<com.thee.the_e.colony.ColonyIntegration.Want> wants =
                com.thee.the_e.colony.ColonyDemand.wants(server, settlement);
        if (wants.isEmpty()) {
            return 0;
        }
        SettlementData data = SettlementData.get(server);
        int wanted = 0;
        for (com.thee.the_e.colony.ColonyIntegration.Want want : wants) {
            if (want.wants(item)) {
                wanted += Math.max(0, want.count() - covered(data, settlement, want));
            }
        }
        if (wanted <= 0) {
            return 0;
        }
        int room = data.stock(settlement).remainingCapacity() - data.inboundCargo(settlement.id(), item);
        return Math.max(0, Math.min(wanted, room));
    }

    // How much of one request is already taken care of: on the road to this colony, or
    // delivered and still walking to the Warehouse (see delivered()), summed over every item
    // that satisfies it.
    static int covered(SettlementData data, Settlement settlement,
            com.thee.the_e.colony.ColonyIntegration.Want want) {
        final java.util.Set<Item> candidates = new java.util.HashSet<>(data.inboundItems(settlement.id()));
        final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger != null) {
            candidates.addAll(ledger.goods().keySet());
        }
        final String prefix = settlement.id() + "|";
        for (String key : RECENT_DELIVERIES.keySet()) {
            if (key.startsWith(prefix)) {
                final net.minecraft.resources.ResourceLocation id =
                        net.minecraft.resources.ResourceLocation.tryParse(key.substring(prefix.length()));
                if (id != null) {
                    candidates.add(BuiltInRegistries.ITEM.get(id));
                }
            }
        }
        int covered = 0;
        for (Item candidate : candidates) {
            if (want.wants(candidate)) {
                covered += data.inboundCargo(settlement.id(), candidate) + delivered(data, settlement, candidate);
            }
        }
        return covered;
    }

    // Goods that have ARRIVED for this colony but cannot have reached the Builder yet.
    //
    // THE DUPLICATE-ORDER GAP (thee 1.44.0). `inboundCargo` covers a load until it unloads
    // into the station ledger. After that it walks: the station hands it into the hut, a
    // Courier collects it, the Warehouse takes it, and only then does Minecolonies re-resolve
    // the open request against the Warehouse and drop it from the player queue we read. That
    // walk takes minutes, and for all of it the request still reads as unmet -- so the next
    // scan ordered the same stone bricks again from somebody else.
    //
    // Two measures of the same goods along that walk, and the LARGER is used, never the sum:
    //   - the ledger's stock above quota: delivered and not yet handed into the hut. This is
    //     the one that lasts if the colony goes dormant, when handOff cannot run at all.
    //   - recent deliveries: anything unloaded here inside DELIVERY_MEMORY_TICKS, which
    //     covers the hut, the Courier and the Warehouse legs the ledger cannot see.
    static int delivered(SettlementData data, Settlement settlement, Item item) {
        int aboveQuota = 0;
        final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger != null) {
            aboveQuota = Math.max(0, data.stock(settlement).count(item) - ledger.keep(item));
        }
        int recent = 0;
        final long[] entry = RECENT_DELIVERIES.get(deliveryKey(settlement.id(), item));
        final MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (entry != null && server != null
                && server.overworld().getGameTime() - entry[1] < DELIVERY_MEMORY_TICKS) {
            recent = (int) entry[0];
        }
        return Math.max(aboveQuota, recent);
    }

    // Ten minutes: two scans at the default scan_interval_ticks, and comfortably longer than a
    // hand-off, a Courier round and a request retry. Too long only delays a SECOND, separate
    // request for the same item by that much, which is the cheap side to err on.
    private static final long DELIVERY_MEMORY_TICKS = 12_000L;

    // settlement|item -> {amount, last delivery tick}. NOT PERSISTED: a restart forgets it,
    // and the worst that costs is one duplicate order for goods mid-walk at shutdown.
    private static final Map<String, long[]> RECENT_DELIVERIES = new java.util.HashMap<>();

    private static String deliveryKey(UUID settlement, Item item) {
        return settlement + "|" + BuiltInRegistries.ITEM.getKey(item);
    }

    // Deliveries inside the window accumulate; an old entry is replaced rather than added to.
    static void rememberDelivery(UUID settlement, Item item, int amount, long gameTime) {
        RECENT_DELIVERIES.compute(deliveryKey(settlement, item), (key, entry) ->
                entry != null && gameTime - entry[1] < DELIVERY_MEMORY_TICKS
                        ? new long[] {entry[0] + amount, gameTime}
                        : new long[] {amount, gameTime});
    }

    // `distance` is how far the goods would have to come. Past `bulk_min_distance` the
    // destination orders a MULTIPLE of its ordinary shortfall, because a supplier that far
    // away is serviced rarely and stocking one shipment's worth is not worth the trip — the
    // same reasoning that makes a remote outpost order by the pallet rather than by the box.
    //
    // This is where "long-haul consignments" actually had to live. Raising `max_load` alone
    // (the first attempt) did nothing measurable: the load a match produces is bounded by
    // BOTH the load cap and this shortfall, and the shortfall is far smaller. Its ceiling is
    // `lineTotal / durationDays x target_days x deficit_factor`, which even for the largest
    // bill line observed on the live server (1,470 crimson stem over 7 days) comes to ~472 —
    // under the 512 a Township could already carry. The cap was never the binding constraint,
    // so multiplying it raised a ceiling nothing ever reached.
    private static int billDeficit(MinecraftServer server, MarketConfig.Caravans config,
            Settlement settlement, Item item, int distance) {
        // Stock ALREADY ON THE ROAD counts as if it had arrived. It has been paid for and
        // it is coming; ordering against it again is how one shortfall becomes five
        // shipments.
        SettlementData data = SettlementData.get(server);
        int incoming = data.inboundCargo(settlement.id(), item);
        final com.thee.the_e.stock.StockSource stock = data.stock(settlement);
        double gap = adequate(server, settlement, item, bulkFactor(config, distance)) * config.deficitFactor()
                - stock.count(item) - incoming;
        return (int) Math.max(0.0D, Math.min(gap, stock.remainingCapacity() - incoming));
    }

    // Returns true when the caravan is done and should be removed. A caravan whose
    // destination is full stays loaded and retries — goods in transit are never voided
    // for lack of shelf space, the caravan just queues to unload.
    private static boolean unload(MinecraftServer server, SettlementData data, Caravan caravan, long gameTime) {
        // If the horse is on view, put it back into the record first: it is about to be handed
        // to the next leg or stabled, and its latest state (a wound taken in view) goes with it.
        Mounts.hide(server, caravan);
        Settlement destination = data.byId(caravan.destinationId());
        if (destination == null) {
            return returnToOrigin(server, data, caravan);
        }
        // A relay's first leg "arriving" at the bridge is not a delivery — the bridge
        // already earned its fee at dispatch and never takes custody of goods it did not
        // buy. Forward it on rather than depositing into the bridge's own warehouse.
        if (caravan.finalDestination().isPresent()) {
            return forwardRelay(server, data, caravan, destination, gameTime);
        }
        // A leg of a routed sale (1.50.0, #32): the goods belong to the sale, which delivers them
        // here or sends them on. The crew then goes home like any other.
        if (caravan.shipmentId().isPresent()) {
            final boolean hadCargo = !caravan.isEmpty();
            for (Map.Entry<Item, Integer> entry : Map.copyOf(caravan.cargo()).entrySet()) {
                final int taken = TradeNetwork.arrived(server, data, caravan.shipmentId().get(), destination,
                        entry.getKey(), entry.getValue(), gameTime);
                if (taken > 0) {
                    caravan.unload(entry.getKey(), taken);
                }
            }
            if (!caravan.isEmpty()) {
                data.setDirty();
                return false;
            }
            if (hadCargo) {
                com.thee.the_e.stock.StationStats.caravanArrived(data, destination.id());
            }
            if (caravan.returnLeg()) {
                // A leg this colony's own crew fetched from an outpost (#116): it is home.
                caravan.mount().ifPresent(mount -> Mounts.stable(server, destination.dimension(), mount));
            } else {
                sendHome(server, data, caravan, destination, data.byId(caravan.originId()), gameTime);
            }
            data.setDirty();
            return true;
        }

        final boolean carried = !caravan.isEmpty();
        for (Map.Entry<Item, Integer> entry : Map.copyOf(caravan.cargo()).entrySet()) {
            // Before the deposit: arriving cargo starts a fresh clock only on a shelf that
            // was bare. See PricingEngine.execute for why the ordering matters.
            data.stock(destination).markFreshIfEmpty(entry.getKey(), gameTime);
            int accepted = data.stock(destination).deposit(entry.getKey(), entry.getValue());
            if (accepted > 0) {
                caravan.unload(entry.getKey(), accepted);
                rememberDelivery(destination.id(), entry.getKey(), accepted, gameTime);
                com.thee.the_e.stock.StationStats.received(data, destination.id(), entry.getKey(), accepted);
                TradeNetwork.countOffOrders(data, destination, entry.getKey(), accepted);
            }
        }

        if (caravan.isEmpty()) {
            if (carried) {
                com.thee.the_e.stock.StationStats.caravanArrived(data, destination.id());
            }
            // Goods delivered — release the payment that was withheld at dispatch.
            Settlement origin = data.byId(caravan.originId());
            if (origin == null) {
                // The colony that sold it is gone, and the money with it.
                com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.LOST,
                        caravan.payment());
            }
            if (origin != null && caravan.payment() > 0L) {
                // The origin supplied these goods, so it earns standing here. Most of what
                // reaches a busy hub arrives by caravan rather than over the counter, so a
                // board without settlements on it would describe a small slice of who
                // actually keeps the place stocked.
                destination.recordBillContribution(origin.id(), origin.name(), caravan.payment(), true);
                // Through Economy.settleSale (1.50.0, #32): the market fee comes off the goods,
                // and the sale mints the seller's bonus. A caravan carries goods and freight as ONE
                // figure, so the freight share is taken back out with the same formula that put
                // it in (freightShare).
                // From an outpost there was none to put in (roadFreight), so there is none to take out.
                final long freightPart = isOutpost(data, origin) ? 0L
                        : freightShare(caravan.payment(), distanceBetween(origin, destination));
                final long paid = com.thee.the_e.market.Economy.settleSale(server, data, origin, destination,
                        caravan.payment() - freightPart, freightPart, gameTime);
                DebugLog.log(server, DebugLog.Channel.CARAVAN, () ->
                        "arrived at " + destination.name() + " from " + origin.name() + "; "
                                + origin.name() + " paid " + DebugLog.spurs(paid) + " spurs");
                TreasuryService.recordTrade(origin, paid, gameTime);
            }
            if (caravan.returnLeg()) {
                // Home. The horse walks back into its Stable.
                caravan.mount().ifPresent(mount -> Mounts.stable(server, destination.dimension(), mount));
            } else {
                // The crew is at the destination with an empty hold, and it always goes home now
                // (#7): with something the origin is short of if there is any, empty otherwise.
                sendHome(server, data, caravan, destination, origin, gameTime);
            }
            data.setDirty();
            return true;
        }
        // Still holding goods: destination is at tier capacity. Leave it parked.
        data.setDirty();
        return false;
    }

    // The crew going home - ALWAYS, since #7 (the user's ruling: "they gotta walk back home").
    //
    // If the destination holds something the origin is short of, the crew carries it, priced,
    // paid for and conserved by exactly the machinery every other shipment uses, because it IS
    // one: bestMove picks it, dispatch moves it. The horse's room counts toward the load.
    //
    // If there is nothing worth carrying, the crew goes home empty. Up to 1.47.0 it did not go
    // back at all ("a settlement does not send a wagon across a continent empty"); now there is
    // a real horse to bring back, and a crew that never came home would be a horse that never
    // did. An empty return carries no payment, rolls the same road risk and is drawn like any
    // other caravan.
    //
    // It walks home over the road between the two (which may differ from the way it came, for
    // a relay), or back along the leg it just walked if that road has since been cut.
    private static void sendHome(MinecraftServer server, SettlementData data, Caravan caravan,
            Settlement destination, @Nullable Settlement origin, long gameTime) {
        final Optional<Mount> mount = caravan.mount();
        if (origin == null) {
            // Nowhere to go home to. The horse still has a Stable somewhere: put it back.
            mount.ifPresent(m -> Mounts.stable(server, destination.dimension(), m));
            return;
        }
        List<BlockPos> route = caravanRoute(server, data, destination, origin);
        if (route == null) {
            final List<BlockPos> back = new ArrayList<>(caravan.route());
            java.util.Collections.reverse(back);
            route = back;
        }

        if (data.hasStation(destination) && data.hasStation(origin)) {
            MarketConfig.Caravans config = MarketData.config().caravans();
            // Tier is the DESTINATION's, because on the way home the destination is the one
            // acting - the same rule scanForTrades uses for its hub. Unless the crew is leaving an
            // outpost (#116), which has no town hall to have a level: it is the crew's own colony
            // that came for the goods, so the load is sized by the colony it is going home to.
            String tier = com.thee.the_e.colony.ColonyLevel.key(server, hauler(data, destination, origin));
            Match counter = bestMove(server, config, tier, destination, origin, java.util.Set.of(),
                    mount.map(Mount::capacity).orElse(0));
            if (counter != null) {
                Dispatch sent = dispatch(server, data, destination, destination, origin,
                        counter.item(), counter.amount(), gameTime, true, route, mount);
                if (sent.ok()) {
                    DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                            "%s -> %s: return leg, %d x %s carried home",
                            destination.name(), origin.name(), sent.shipped(),
                            BuiltInRegistries.ITEM.getKey(counter.item()).getPath()));
                    return;
                }
            }
        }

        final Caravan home = depart(server, data, destination.id(), origin.id(), destination, origin,
                Map.of(), 0L, Optional.empty(), gameTime, true, route, mount);
        data.addCaravan(home);
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                "%s -> %s: crew heading home empty%s, arriving in %s",
                destination.name(), origin.name(),
                mount.map(m -> " on " + m.name()).orElse(""),
                DebugLog.ticksAsTime(home.arrivesTick() - gameTime)));
    }

    // A caravan's horse died where a player could see it (Mounts.onDeath). It is dead; the crew
    // walks the rest of the road from where it fell, at walking pace.
    public static void mountDied(MinecraftServer server, UUID caravanId) {
        final SettlementData data = SettlementData.get(server);
        final long now = server.overworld().getGameTime();
        for (Caravan caravan : data.caravans()) {
            if (!caravan.id().equals(caravanId) || caravan.mount().isEmpty()) {
                continue;
            }
            final Settlement from = data.byId(caravan.originId());
            final Settlement to = data.byId(caravan.destinationId());
            final double length = caravan.route().size() >= 2 ? RoadRoute.length(caravan.route())
                    : from != null && to != null ? distanceBetween(from, to) : 0.0D;
            final double left = (1.0D - caravan.progress(now)) * length;
            final String name = caravan.mount().get().name();
            caravan.dismount(now, now + (long) Math.ceil(left * TICKS_PER_BLOCK));
            data.setDirty();
            DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                    "%s -> %s: the caravan's horse %s died on the road; walking the last %d blocks",
                    from == null ? "<gone>" : from.name(), to == null ? "<gone>" : to.name(), name, (int) left));
            notifyOwner(server, from, String.format("%s, carrying a caravan from %s, died on the road.",
                    name, from == null ? "<gone>" : from.name()));
            return;
        }
    }

    // Builds a Caravan WITHOUT dispatching one, for the test harness.
    //
    // Deliberately not a second dispatch path and named so nobody can mistake it for one:
    // it withdraws nothing, pays nobody, rolls nothing and never reaches SettlementData.
    // The constructor stays package-private so `depart` remains the only way a caravan can
    // actually come into existence in play; this exists because the harness lives in
    // another package and needs a subject to assert about.
    public static Caravan harnessCaravan(java.util.UUID originId, java.util.UUID destinationId,
            Map<Item, Integer> cargo, long departedTick, long arrivesTick, long payment,
            boolean mounted, Optional<Long> failsAtTick, boolean returnLeg) {
        return harnessCaravan(originId, destinationId, cargo, departedTick, arrivesTick, payment,
                mounted, failsAtTick, returnLeg, List.of(), Optional.empty());
    }

    public static Caravan harnessCaravan(java.util.UUID originId, java.util.UUID destinationId,
            Map<Item, Integer> cargo, long departedTick, long arrivesTick, long payment,
            boolean mounted, Optional<Long> failsAtTick, boolean returnLeg, List<BlockPos> route,
            Optional<Mount> mount) {
        return new Caravan(UUID.randomUUID(), originId, destinationId, cargo, departedTick,
                arrivesTick, payment, Optional.empty(), mounted, failsAtTick, returnLeg, route, mount,
                Optional.empty(), 0.0D, Optional.empty());
    }

    // The staging pass and one caravan's arrival, run NOW, for the test harness: in play both
    // happen on the tick's own interval, which a scenario cannot wait for.
    public static void harnessStaging(MinecraftServer server, long gameTime) {
        tickStaging(server, SettlementData.get(server), gameTime);
    }

    // True when the caravan is done; it is then taken off the road as the tick would.
    public static boolean harnessArrive(MinecraftServer server, Caravan caravan, long gameTime) {
        final SettlementData data = SettlementData.get(server);
        if (!unload(server, data, caravan, gameTime)) {
            return false;
        }
        data.removeCaravan(caravan);
        return true;
    }

    // The re-timing a dead horse causes, for the test harness.
    public static void harnessDismount(Caravan caravan, long gameTime, long newArrivesTick) {
        caravan.dismount(gameTime, newArrivesTick);
    }

    // Resolve a caravan as lost RIGHT NOW, whatever its rolled fate was.
    //
    // The one way the physical layer may change an outcome, and it is deliberate: a porter
    // a player or a mob actually killed is a thing that visibly happened in the world, and
    // having the shipment arrive anyway because the dice said so would be worse than the
    // determinism it protects. Everything else about the hybrid model still holds - this is
    // a real event with a real cause, not a re-roll.
    //
    // Returns false if no such caravan is in flight, which is the normal race when two
    // things kill the same porter in one tick.
    public static boolean loseInTransit(MinecraftServer server, UUID caravanId, String reason) {
        SettlementData data = SettlementData.get(server);
        long gameTime = server.overworld().getGameTime();
        for (Caravan caravan : List.copyOf(data.caravans())) {
            if (!caravan.id().equals(caravanId)) {
                continue;
            }
            resolveLoss(server, data, caravan, gameTime, reason);
            data.removeCaravan(caravan);
            return true;
        }
        return false;
    }

    // A caravan taken on the road. The cargo is gone; the buyer gets its money back.
    //
    // WHY THE BUYER IS REFUNDED AND THE ORIGIN IS NOT PAID: the payment was withdrawn at
    // dispatch and is owed to the origin ON DELIVERY. Nothing was delivered, so the debt
    // never matured. Paying the origin anyway would mean a lost caravan enriched the
    // seller and robbed the buyer of both goods and coin, which is the wrong way round -
    // the seller is the one who put goods on the road, so the seller is the one who loses
    // them. Coin is conserved either way, which is what keeps this off the faucet list.
    //
    // A RELAY BRIDGE KEEPS ITS FEE. It was paid at dispatch for providing a route, and the
    // route existed; it does not insure the cargo that travelled over it.
    private static void resolveLoss(MinecraftServer server, SettlementData data, Caravan caravan,
            long gameTime, String reason) {
        // The horse, if it is in front of somebody, bolts and stays in the world. Off view it is
        // lost with the caravan.
        Mounts.bolt(server, caravan.id());
        if (caravan.shipmentId().isPresent() && !caravan.isEmpty()) {
            TradeNetwork.lost(server, caravan.shipmentId().get(), caravan.totalCargo(), reason);
        }
        Settlement origin = data.byId(caravan.originId());
        Settlement buyer = data.byId(caravan.finalDestination().orElse(caravan.destinationId()));
        if (buyer != null && caravan.payment() > 0L) {
            buyer.addTreasury(caravan.payment());
            com.thee.the_e.stock.StationStats.spent(data, buyer.id(), -caravan.payment());
        }

        final String originName = origin == null ? "<gone>" : origin.name();
        final String buyerName = buyer == null ? "<gone>" : buyer.name();
        final int lost = caravan.totalCargo();
        theE.LOGGER.info("[{}] caravan {} lost en route {} -> {} ({}): {} item(s), {} refunded to {}",
                theE.MODID, caravan.id(), originName, buyerName, reason, lost, caravan.payment(),
                buyerName);
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                "%s -> %s: caravan LOST en route (%s), %d item(s), %s spurs refunded to %s",
                originName, buyerName, reason, lost, DebugLog.spurs(caravan.payment()), buyerName));

        // The two settlements that actually lost something hear about it. Everyone else
        // would be reading someone else's mail.
        final String horse = caravan.mount().map(m -> " " + m.name() + " was with it.").orElse("");
        if (caravan.isEmpty() && caravan.payment() <= 0L) {
            // A crew walking home empty (#7): nothing was sold, so only its home colony hears.
            notifyOwner(server, buyer, String.format(
                    "The caravan crew heading home from %s was lost on the road (%s).%s",
                    originName, reason, horse));
            data.setDirty();
            return;
        }
        notifyOwner(server, origin, String.format(
                "A caravan from %s to %s was lost on the road (%s): %d item(s).%s",
                originName, buyerName, reason, lost, horse));
        notifyOwner(server, buyer, String.format(
                "A caravan from %s was lost on the road; %s spurs refunded.",
                originName, DebugLog.spurs(caravan.payment())));
        data.setDirty();
    }

    // Tells a settlement's owner something, if the settlement has one and they are online.
    // Silent otherwise: there is no offline mail system, and inventing one for this would
    // be a bigger feature than the thing it is reporting.
    private static void notifyOwner(MinecraftServer server, @Nullable Settlement settlement, String message) {
        if (settlement == null) {
            return;
        }
        settlement.owner().ifPresent(ownerId -> {
            net.minecraft.server.level.ServerPlayer player = server.getPlayerList().getPlayer(ownerId);
            if (player != null) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(message));
            }
        });
    }

    // Destination no longer exists (removed, or foreclosed away). Put the goods back
    // where they came from rather than deleting them silently.
    private static boolean returnToOrigin(MinecraftServer server, SettlementData data, Caravan caravan) {
        Settlement origin = data.byId(caravan.originId());
        if (origin != null && caravan.mount().isPresent()) {
            // The horse goes home whatever happens to the goods. Cleared from the record so a
            // caravan that has to wait here for shelf room cannot stable it twice.
            Mounts.stable(server, origin.dimension(), caravan.mount().get());
            caravan.setMount(Optional.empty());
        }
        if (caravan.shipmentId().isPresent()) {
            if (origin == null) {
                TradeNetwork.lost(server, caravan.shipmentId().get(), caravan.totalCargo(),
                        "both ends of a leg are gone");
            } else {
                TradeNetwork.legStalled(server, caravan.shipmentId().get(), origin.id(), caravan.totalCargo(),
                        "the colony it was walking to is gone");
            }
            for (Map.Entry<Item, Integer> entry : Map.copyOf(caravan.cargo()).entrySet()) {
                caravan.unload(entry.getKey(), entry.getValue());
            }
            data.setDirty();
            return true;
        }
        if (origin == null) {
            theE.LOGGER.error("[{}] caravan {} lost: both origin and destination are gone, {} item(s) dropped",
                    theE.MODID, caravan.id(), caravan.totalCargo());
            return true;
        }
        // The buyer's coin is NOT credited here. The sale never completed, and that money
        // was withdrawn from a settlement that no longer exists — paying it to the origin
        // as well as returning the goods would mint coin out of a deleted settlement.

        for (Map.Entry<Item, Integer> entry : Map.copyOf(caravan.cargo()).entrySet()) {
            int accepted = data.stock(origin).deposit(entry.getKey(), entry.getValue());
            if (accepted > 0) {
                caravan.unload(entry.getKey(), accepted);
            }
        }
        if (caravan.isEmpty()) {
            theE.LOGGER.warn("[{}] caravan {} returned to {}: destination no longer exists",
                    theE.MODID, caravan.id(), origin.name());
            data.setDirty();
            return true;
        }
        data.setDirty();
        return false;
    }

    // A relay caravan reaching its bridge. The bridge's fee was already paid at the
    // original dispatch, so nothing happens to ITS treasury or stock here — this leg simply
    // re-departs toward the real destination, carrying the same cargo and the same
    // origin-owed payment the first leg was already holding.
    //
    // If the true destination has vanished in the meantime, this falls back to
    // returnToOrigin exactly as an ordinary caravan would: the goods return to the true
    // origin, and — for the same reason returnToOrigin never credits one — the payment does
    // not either, because it was withdrawn from a settlement that, by this point, no longer
    // exists to have paid it honestly.
    private static boolean forwardRelay(MinecraftServer server, SettlementData data, Caravan caravan,
            Settlement bridge, long gameTime) {
        UUID finalId = caravan.finalDestination().orElseThrow();
        Settlement finalDestination = data.byId(finalId);
        if (finalDestination == null) {
            return returnToOrigin(server, data, caravan);
        }
        // The second leg walks too, so it needs its own sign path (#7). If the road onward was
        // cut while the first leg travelled, the caravan waits at the bridge and tries again
        // each check rather than walking a straight line.
        final List<BlockPos> route = caravanRoute(server, data, bridge, finalDestination);
        if (route == null) {
            DebugLog.logOnChange(server, DebugLog.Channel.CARAVAN, caravan.id() + ":road", "cut",
                    () -> bridge.name() + " -> " + finalDestination.name()
                            + ": relay waiting at the bridge, no road onward");
            return false;
        }

        Caravan nextLeg = depart(server, data, caravan.originId(), finalId, bridge, finalDestination,
                caravan.cargo(), caravan.payment(), Optional.empty(), gameTime, caravan.returnLeg(),
                route, caravan.mount());
        long travel = nextLeg.arrivesTick() - gameTime;
        data.addCaravan(nextLeg);

        Settlement origin = data.byId(caravan.originId());
        String originName = origin == null ? "<gone>" : origin.name();
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                "%s -> %s -> %s: relay forwarded, %d blocks, arriving in %s",
                originName, bridge.name(), finalDestination.name(),
                distanceBetween(bridge, finalDestination), DebugLog.ticksAsTime(travel)));
        data.setDirty();
        return true;
    }
}
