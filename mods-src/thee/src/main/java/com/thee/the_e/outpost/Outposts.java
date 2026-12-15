package com.thee.the_e.outpost;

import java.util.List;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.ClaimService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;

// THE OUTPOST (thee 1.72.0, gonkhub/gonkas-mc-nations#116): one block any player can place, that
// claims the ground round it.
//
// The user's rulings, 2026-12-12:
//   - NO CAP, A RISING PRICE. The first is free; each one after costs `outpost_price_step` spurs
//     for every outpost the player already holds. Paid from their own coins as the block goes
//     down, to nobody - it is a sink.
//   - 512 BLOCKS FROM ANY OTHER OUTPOST AND FROM ANY COLONY'S BORDERS (`outpost_spacing_blocks`).
//     The cap that stops a trade road being lined with them is the ground itself.
//   - THE CLAIM IS 5x5 CHUNKS about the chunk the block stands in (`outpost_radius_chunks`).
//   - IT TRADES LIKE A COLONY, BY HAND. First ruled "relay and claim only"; the user took that
//     back the same day: "why is anybody building a road to an outpost if it doesn't buy or sell
//     goods? ... we should just treat them like a colony. It's just the way that their inventory
//     and market behaviours function is different. It's a lot more manual because they're not
//     using colonists to do it." And the Mechanical Broker is how: "that's supposed to be our
//     thing that non-colony players are interfacing with."
//
// SO AN OUTPOST IS A SETTLEMENT WITH A STATION AND NO COLONY. found() makes it one: a Settlement
// record owned by the player, and a station ledger whose one frontage is the outpost block. From
// there the whole trade layer treats it as it treats a colony, because that is all a colony ever
// was to the trade layer - TradeNetwork links it by whatever reaches its block (a Create station
// within range, a signposted road passing near), buyers pull what it has for sale, its orders are
// filled, it is paid into its own bank and it shows on the trade map. What it lacks is everything
// colonists did:
//
//   - nothing is fetched from a Warehouse and nothing carried in. Its owner's Mechanical Broker
//     SHELVES goods for sale (shelve) and COLLECTS what has arrived (collect), free: it is their
//     own shelf.
//   - it asks for nothing on its own. No citizens means no requests, no luxuries and no food need;
//     what it buys is what its owner orders, from the world map, standing in it.
//   - its money is its owner's: `/outpost deposit` and `/outpost withdraw`.
//
// WHAT THE CLAIM STOPS is OutpostProtection for hands, pistons and explosions, and
// settlement.Claims for everything written against "claimed ground" - fire today, the Sculk
// when it is switched on. An outpost is added to Claims.covers and inherits both.
//
// HOW IT IS REACHED (the user's rulings, 2026-12-12):
//   - BY ROAD, when a signposted road passes within `outpost_road_range` of the block: "being
//     near a road is enough". Nothing is built at the outpost. caravan.RoadRoute.outpostRoad.
//   - BY THE COLONY'S CREW. "The colony's crew comes for them": a load leaving an outpost is
//     fetched by the colony at the other end of the road, on its own food and horses, and that
//     colony pays no freight for it. So two outposts never trade by road with each other, only
//     through a colony. caravan.CaravanService.hauler.
//   - BY RAIL, as a colony is: a Create station within range of the block.
//   - NOT BY WATER. A dock is a colony's building, and a port needs a colony.
public final class Outposts {

    public static final DeferredBlock<OutpostBlock> BLOCK = theE.BLOCKS.registerBlock("outpost", OutpostBlock::new,
            BlockBehaviour.Properties.ofFullCopy(Blocks.LODESTONE)
                    // Not to be shoved over a border by a piston, or carried off on a contraption.
                    .pushReaction(PushReaction.BLOCK)
                    .explosionResistance(1_200.0F));

    public static final DeferredItem<BlockItem> ITEM = theE.ITEMS.registerSimpleBlockItem(BLOCK);

    public enum Refusal {
        OK,
        // Placed by a machine. An outpost is somebody's, and a deployer is nobody.
        NOT_BY_HAND,
        IN_A_COLONY,
        NEAR_A_COLONY,
        NEAR_AN_OUTPOST,
        CANNOT_PAY
    }

    // `price` is what it will cost; `near` and `distance` say what is too close, when something is.
    public record Check(Refusal refusal, long price, String near, int distance) {
        public boolean ok() {
            return refusal == Refusal.OK;
        }
    }

    private Outposts() {
    }

    // Forces class initialization so the DeferredRegister entries above exist before the registry
    // events fire. Called from the mod constructor.
    public static void init() {
    }

    public static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(ITEM);
        }
    }

    // What this player's NEXT outpost costs: nothing for the first, then a step for each one
    // they hold that is not a frontier camp. Nothing at all while money is switched off.
    //
    // The price does not ask where the next one goes: a camp costs what any outpost would, and
    // only stops counting once it stands. So a player whose first outpost is a camp gets the
    // second free too, and one who holds a near outpost pays a step for each camp, every camp the
    // same step (#130: "a second outpost past 30k costs what the first one did").
    public static long price(MinecraftServer server, UUID owner) {
        if (!Economy.enabled()) {
            return 0L;
        }
        int counted = 0;
        for (Outpost outpost : OutpostData.get(server).all()) {
            if (outpost.owner().equals(owner) && !camp(outpost)) {
                counted++;
            }
        }
        return Math.max(0L, MarketData.config().claims().outpostPriceStep()) * counted;
    }

    // ---- frontier camps (thee 1.73.0, gonkhub/gonkas-mc-nations#130) -----------------------
    //
    // An outpost far out is a waypoint for everyone exploring past it. Past the first frontier
    // line (`claims.frontier_camp_distance`, 30,000 blocks) it is a FRONTIER CAMP: it does not
    // raise the price of its owner's next outpost, it is on a road from `frontier_camp_road_range`
    // away instead of `outpost_road_range`, and everyone's world map marks it with its distance
    // (FrontierCampNetwork). Nothing is saved: it is where the block stands.
    //
    // MEASURED AS ATLAS MEASURES ITS FRONTIER TIERS: straight-line blocks from x=0, z=0, in the
    // overworld only. Atlas's frontier is a geography of the overworld, and a nether outpost
    // 30,000 out would be a quarter of a million overworld blocks away.

    // Whole blocks from x=0, z=0 to here.
    public static int distanceOut(BlockPos pos) {
        return (int) Math.min(Integer.MAX_VALUE, Math.floor(Math.hypot(pos.getX(), pos.getZ())));
    }

    // Would an outpost here be a frontier camp?
    public static boolean camp(ResourceKey<Level> dimension, BlockPos pos) {
        final int line = MarketData.config().claims().frontierCampDistance();
        return line > 0 && dimension == Level.OVERWORLD && Math.hypot(pos.getX(), pos.getZ()) >= line;
    }

    public static boolean camp(Outpost outpost) {
        return camp(outpost.dimension(), outpost.pos());
    }

    // How near a signposted road has to pass an outpost here for it to be on that road.
    public static int roadRange(ResourceKey<Level> dimension, BlockPos pos) {
        final MarketConfig.Claims config = MarketData.config().claims();
        return camp(dimension, pos) ? Math.max(config.outpostRoadRange(), config.frontierCampRoadRange())
                : config.outpostRoadRange();
    }

    // "Frontier camp - 34,200 blocks out": what the map and the announcement call one. Rounded down
    // to the hundred, as a traveller would give it.
    public static String campDistance(int blocksOut) {
        return String.format(java.util.Locale.ROOT, "%,d", blocksOut / 100 * 100);
    }

    // "A frontier camp went up 34,200 blocks out: Gonk's outpost."
    public static net.minecraft.network.chat.Component campAnnouncement(String name, int blocksOut) {
        return net.minecraft.network.chat.Component.literal("A frontier camp went up " + campDistance(blocksOut)
                + " blocks out: " + name + ".").withStyle(net.minecraft.ChatFormatting.GOLD);
    }

    // May an outpost go here, and what would it cost this player? Does not ask whether they can
    // pay: that is the last thing found out, as the money is taken.
    public static Check check(MinecraftServer server, UUID owner, ResourceKey<Level> dimension, BlockPos pos) {
        final MarketConfig.Claims config = MarketData.config().claims();
        final int spacing = Math.max(0, config.outpostSpacingBlocks());
        final long price = price(server, owner);

        String nearest = "";
        double nearestBy = Double.MAX_VALUE;
        for (ColonySquare colony : colonies(server)) {
            if (colony.dimension() != dimension) {
                continue;
            }
            final double away = colony.distanceTo(pos);
            if (away < nearestBy) {
                nearestBy = away;
                nearest = colony.name();
            }
        }
        if (nearestBy <= 0.0D) {
            return new Check(Refusal.IN_A_COLONY, price, nearest, 0);
        }
        if (nearestBy < spacing) {
            return new Check(Refusal.NEAR_A_COLONY, price, nearest, (int) nearestBy);
        }
        for (Outpost other : OutpostData.get(server).all()) {
            if (other.dimension() != dimension) {
                continue;
            }
            final double away = Math.hypot(other.pos().getX() - pos.getX(), other.pos().getZ() - pos.getZ());
            if (away < spacing) {
                return new Check(Refusal.NEAR_AN_OUTPOST, price, other.ownerName(), (int) away);
            }
        }
        return new Check(Refusal.OK, price, "", 0);
    }

    // The nearest outpost within `blocks` of here, or null. For anything else that has to keep
    // its distance from one - a new colony's town hall, above all.
    @org.jetbrains.annotations.Nullable
    public static Outpost within(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos, double blocks) {
        Outpost nearest = null;
        double nearestBy = blocks;
        for (Outpost outpost : OutpostData.get(server).all()) {
            if (outpost.dimension() != dimension) {
                continue;
            }
            final double away = Math.hypot(outpost.pos().getX() - pos.getX(), outpost.pos().getZ() - pos.getZ());
            if (away < nearestBy) {
                nearestBy = away;
                nearest = outpost;
            }
        }
        return nearest;
    }

    // THE SAME RULE, PASSED TO COLONIES (the user's ruling, 2026-12-12): a new colony's borders
    // may not come within the spacing of another colony's borders, or of an outpost. Null when a
    // town hall may be founded here; otherwise what to tell the founder.
    //
    // Minecolonies has a rule of its own (`minColonyDistance`), and it measures town hall to town
    // hall. Borders are what the ruling is about, and a colony's borders move as it grows, so a
    // centre-to-centre figure is either too tight beside a large colony or too loose beside a
    // small one. This asks about the borders the new colony would start with.
    @org.jetbrains.annotations.Nullable
    public static String refuseColony(MinecraftServer server, ResourceKey<Level> dimension, BlockPos townHall) {
        final int spacing = Math.max(0, MarketData.config().claims().outpostSpacingBlocks());
        // What a town hall claims the day it is founded: level 1's radius.
        final int own = Math.max(0, MarketData.config().tiers().radiusFor(1)) * 16 + 8;
        for (ColonySquare colony : colonies(server)) {
            if (colony.dimension() != dimension) {
                continue;
            }
            final double dx = Math.max(0, Math.abs(townHall.getX() - colony.centre().getX()) - colony.radius() - own);
            final double dz = Math.max(0, Math.abs(townHall.getZ() - colony.centre().getZ()) - colony.radius() - own);
            final double gap = Math.hypot(dx, dz);
            if (gap < spacing) {
                return "Too near " + colony.name() + ": your borders would be " + (int) gap
                        + " blocks from theirs, and colonies stand " + spacing + " apart";
            }
        }
        final ColonySquare founded = new ColonySquare("", dimension, townHall, own);
        for (Outpost outpost : OutpostData.get(server).all()) {
            if (outpost.dimension() != dimension) {
                continue;
            }
            final double gap = founded.distanceTo(outpost.pos());
            if (gap < spacing) {
                return "Too near " + outpost.ownerName() + "'s outpost: your borders would be " + (int) gap
                        + " blocks from it, and a colony stands " + spacing + " from an outpost";
            }
        }
        return null;
    }

    // Records a new outpost, and makes it a place that trades: a settlement record its owner
    // holds, with a station ledger whose one frontage is the outpost's block. The caller has
    // checked it and taken the money.
    //
    // The outpost and its settlement share one id, so either finds the other with no table
    // between them.
    public static Outpost found(MinecraftServer server, UUID owner, String ownerName, ResourceKey<Level> dimension,
            BlockPos pos) {
        final SettlementData settlements = SettlementData.get(server);
        final OutpostData outposts = OutpostData.get(server);
        final Settlement settlement = settlements.create(freeName(settlements, ownerName), dimension, pos.immutable());
        settlement.setOwner(owner);
        final StationLedger ledger = settlements.ledgerForColonyOrCreate(outposts.takeLedgerId(), dimension);
        ledger.addStation(pos.immutable());
        ledger.bindSettlement(settlement.id());

        final Outpost outpost = new Outpost(settlement.id(), owner, ownerName, dimension, pos.immutable(),
                server.overworld().getGameTime(), List.of());
        outposts.put(outpost);
        com.thee.the_e.caravan.TradeNetwork.invalidate();
        // A camp is news when it goes up, to everyone online (#130). Said once, when it happens:
        // a quiet server says nothing.
        if (camp(dimension, pos) && com.thee.the_e.roads.RoadNews.enabled()) {
            server.getPlayerList().broadcastSystemMessage(campAnnouncement(settlement.name(), distanceOut(pos)),
                    false);
        }
        theE.LOGGER.info("[{}] outpost founded by {} at {} in {}: \"{}\"", theE.MODID, ownerName,
                pos.toShortString(), dimension.location(), settlement.name());
        return outpost;
    }

    // Settlement names are the handle commands use, so each outpost gets one nobody else has.
    private static String freeName(SettlementData settlements, String ownerName) {
        final String base = ownerName + "'s outpost";
        String name = base;
        for (int n = 2; settlements.byName(name) != null; n++) {
            name = base + " " + n;
        }
        return name;
    }

    // The block is gone, so the outpost is: its claim, its place on the network and its record.
    // Whatever was still on its shelf or in its bank goes with it, which is why its owner is not
    // allowed to break the block until both are empty (OutpostProtection.onBreak); this is what
    // an operator's /setblock does.
    public static void lost(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos) {
        final OutpostData outposts = OutpostData.get(server);
        final Outpost outpost = outposts.at(dimension, pos);
        if (outpost == null || !outposts.remove(outpost.id())) {
            return;
        }
        final SettlementData settlements = SettlementData.get(server);
        final StationLedger ledger = settlements.ledgerForSettlement(outpost.id());
        if (ledger != null) {
            ledger.removeStation(pos);
            ledger.bindSettlement(null);
        }
        settlements.remove(outpost.id());
        com.thee.the_e.caravan.TradeNetwork.invalidate();
        theE.LOGGER.info("[{}] outpost of {} at {} in {} is gone", theE.MODID, outpost.ownerName(),
                pos.toShortString(), dimension.location());
    }

    // Is this settlement an outpost's?
    public static boolean isOutpost(MinecraftServer server, UUID settlement) {
        return OutpostData.get(server).byId(settlement) != null;
    }

    // What an outpost is holding that its owner would lose with the block: goods on its shelf
    // and spurs in its bank. Zero and zero means it may be taken down.
    public static boolean empty(MinecraftServer server, Outpost outpost) {
        final SettlementData settlements = SettlementData.get(server);
        final Settlement settlement = settlements.byId(outpost.id());
        final StationLedger ledger = settlements.ledgerForSettlement(outpost.id());
        return (settlement == null || settlement.treasury() <= 0L) && (ledger == null || ledger.totalStored() <= 0);
    }

    // ---- the owner's hands on the shelf ---------------------------------------------------
    //
    // What colonists do at a colony's station, done here by whoever owns the outpost, through a
    // Mechanical Broker standing in it (broker.BrokerTradeService) or any other container handed
    // in. Both are free: it is the owner's own shelf, and no money has changed hands until
    // somebody else buys.

    // Puts up to `count` of `item` from `from` on the outpost's shelf, FOR SALE. Returns how many
    // went. They are marked held (StationLedger.holdAtCounter), which is what makes them
    // something the network may buy and keeps them apart from goods that arrived for the owner.
    public static int shelve(MinecraftServer server, Settlement outpost, net.minecraft.world.Container from,
            net.minecraft.world.item.Item item, int count) {
        final SettlementData settlements = SettlementData.get(server);
        final StationLedger ledger = settlements.ledgerForSettlement(outpost.id());
        if (ledger == null || !ledger.isOutpost() || count <= 0) {
            return 0;
        }
        final com.thee.the_e.stock.SettlementStock stock = settlements.stock(outpost);
        int moving = Math.min(count, stock.remainingCapacity());
        int have = 0;
        for (int slot = 0; slot < from.getContainerSize(); slot++) {
            final net.minecraft.world.item.ItemStack stack = from.getItem(slot);
            if (stack.is(item) && stack.isComponentsPatchEmpty()) {
                have += stack.getCount();
            }
        }
        moving = Math.min(moving, have);
        if (moving <= 0) {
            return 0;
        }
        int remaining = moving;
        for (int slot = 0; slot < from.getContainerSize() && remaining > 0; slot++) {
            final net.minecraft.world.item.ItemStack stack = from.getItem(slot);
            // Plain goods only, as at a colony's counter: the shelf is a count, and a count
            // forgets wear, enchantments and what was inside.
            if (!stack.is(item) || !stack.isComponentsPatchEmpty()) {
                continue;
            }
            final int taken = Math.min(remaining, stack.getCount());
            stack.shrink(taken);
            from.setItem(slot, stack.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : stack);
            remaining -= taken;
        }
        from.setChanged();
        stock.markFreshIfEmpty(item, server.overworld().getGameTime());
        stock.deposit(item, moving);
        ledger.holdAtCounter(item, moving);
        return moving;
    }

    // Takes up to `count` of `item` off the outpost's shelf into `into`. Returns how many went.
    // Goods that arrived for the owner go first; what was shelved for sale only after them, so
    // collecting a delivery does not quietly take stock off the market.
    public static int collect(MinecraftServer server, Settlement outpost, net.minecraft.world.Container into,
            net.minecraft.world.item.Item item, int count) {
        final SettlementData settlements = SettlementData.get(server);
        final StationLedger ledger = settlements.ledgerForSettlement(outpost.id());
        if (ledger == null || !ledger.isOutpost() || count <= 0) {
            return 0;
        }
        final net.minecraft.world.item.ItemStack prototype = new net.minecraft.world.item.ItemStack(item);
        int room = 0;
        for (int slot = 0; slot < into.getContainerSize(); slot++) {
            if (!into.canPlaceItem(slot, prototype)) {
                continue;
            }
            final net.minecraft.world.item.ItemStack stack = into.getItem(slot);
            if (stack.isEmpty()) {
                room += prototype.getMaxStackSize();
            } else if (stack.is(item) && stack.isComponentsPatchEmpty()) {
                room += Math.max(0, stack.getMaxStackSize() - stack.getCount());
            }
        }
        final int moving = settlements.stock(outpost).withdraw(item, Math.min(Math.min(count, room), ledger.count(item)));
        int remaining = moving;
        for (int slot = 0; slot < into.getContainerSize() && remaining > 0; slot++) {
            if (!into.canPlaceItem(slot, prototype)) {
                continue;
            }
            final net.minecraft.world.item.ItemStack stack = into.getItem(slot);
            if (stack.isEmpty()) {
                final int put = Math.min(remaining, prototype.getMaxStackSize());
                into.setItem(slot, new net.minecraft.world.item.ItemStack(item, put));
                remaining -= put;
            } else if (stack.is(item) && stack.isComponentsPatchEmpty() && stack.getCount() < stack.getMaxStackSize()) {
                final int put = Math.min(remaining, stack.getMaxStackSize() - stack.getCount());
                stack.grow(put);
                into.setItem(slot, stack);
                remaining -= put;
            }
        }
        into.setChanged();
        return moving;
    }

    // What to tell a player whose outpost was refused.
    public static String explain(Check check) {
        final int spacing = MarketData.config().claims().outpostSpacingBlocks();
        return switch (check.refusal()) {
            case OK -> "";
            case NOT_BY_HAND -> "An outpost has to be placed by hand";
            case IN_A_COLONY -> "This is " + check.near() + "'s ground. An outpost goes " + spacing
                    + " blocks or more from a colony";
            case NEAR_A_COLONY -> "Too near " + check.near() + ": its border is " + check.distance()
                    + " blocks away and an outpost needs " + spacing;
            case NEAR_AN_OUTPOST -> "Too near " + check.near() + "'s outpost: it is " + check.distance()
                    + " blocks away and outposts stand " + spacing + " apart";
            case CANNOT_PAY -> "Your next outpost costs " + check.price() + " spurs";
        };
    }

    // A colony's borders as a square about its centre, the way the trade map draws them.
    private record ColonySquare(String name, ResourceKey<Level> dimension, BlockPos centre, int radius) {
        // Blocks from `pos` to the nearest edge; zero inside.
        double distanceTo(BlockPos pos) {
            final double dx = Math.max(0, Math.abs(pos.getX() - centre.getX()) - radius);
            final double dz = Math.max(0, Math.abs(pos.getZ() - centre.getZ()) - radius);
            return Math.hypot(dx, dz);
        }
    }

    // Every colony, read from Minecolonies itself so one with no caravan station still counts.
    // Without Minecolonies (the test rig) the settlement records stand in for them.
    private static List<ColonySquare> colonies(MinecraftServer server) {
        final List<ColonySquare> out = new java.util.ArrayList<>();
        if (ColonyIntegration.isAvailable()) {
            for (ColonyIntegration.ColonyRef ref : ColonyIntegration.allColonies()) {
                final BlockPos centre = ColonyIntegration.center(ref);
                if (centre != null) {
                    final String name = ColonyIntegration.nameOf(server, ref);
                    out.add(new ColonySquare(name == null ? "a colony" : name, ref.dimension(), centre,
                            ClaimService.radiusBlocks(ref.id(), ref.dimension())));
                }
            }
            return out;
        }
        for (Settlement settlement : SettlementData.get(server).all()) {
            // An outpost's own record is not a colony; the outposts are counted on their own.
            if (!isOutpost(server, settlement.id())) {
                out.add(new ColonySquare(settlement.name(), settlement.dimension(), settlement.center(), 48));
            }
        }
        return out;
    }
}
