package com.thee.the_e.market;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig.Charter;
import com.thee.the_e.market.MarketConfig.StartingStock;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// Chartering a village into a settlement (ECONOMY_DESIGN.md §6.1).
//
// **Paid in emeralds, never coins.** Numismatics ships no recipe for any coin — verified
// against the jar, its only recipes are for blocks and cards — so the sole way coins enter
// the world is a settlement paying a player for goods. Chartering is the act that creates
// the money supply, which means it cannot itself cost money. Emeralds work because villager
// trading is available before any settlement exists, and under Pillar C emeralds are a
// commodity rather than a currency, so burning them here is a clean sink.
//
// The village centre is the vanilla MEETING point-of-interest — the bell. That is
// Minecraft's own definition of where a village is, it cannot be faked without deliberately
// placing a bell (which is a reasonable act of founding), and it gives the settlement a
// stable, meaningful centre rather than wherever the player happened to stand.
public final class CharterService {
    public enum Result {
        OK,
        NO_VILLAGE,
        ALREADY_CHARTERED,
        LEVEL_TOO_LOW,
        NOT_ENOUGH_EMERALDS,
        NAME_TAKEN,
        BAD_NAME
    }

    // What a charter would cost and whether it can go ahead. `centre` is the bell.
    public record Offer(Result result, BlockPos centre, int requiredLevel, int xpCost, int emeraldCost,
            int playerLevel, int playerEmeralds) {
        public boolean available() {
            return result == Result.OK;
        }
    }

    private CharterService() {
    }

    public static Charter config() {
        return MarketData.config().charter();
    }

    // The bell nearest the player, if one is close enough to count as standing in a village.
    public static Optional<BlockPos> findVillageCentre(ServerLevel level, BlockPos pos) {
        PoiManager poi = level.getPoiManager();
        return poi.findClosest(
                holder -> holder.is(PoiTypes.MEETING),
                pos,
                config().villageSearchRadius(),
                PoiManager.Occupancy.ANY);
    }

    // Everything the charter screen needs. Reports *why* it is unavailable rather than a
    // bare boolean, so the player is told what is missing instead of just being refused.
    public static Offer quote(ServerPlayer player) {
        Charter charter = config();
        ServerLevel level = player.serverLevel();
        BlockPos playerPos = player.blockPosition();

        int emeralds = countEmeralds(player);
        Optional<BlockPos> centre = findVillageCentre(level, playerPos);
        if (centre.isEmpty()) {
            return new Offer(Result.NO_VILLAGE, playerPos, charter.requiredLevel(), charter.xpCost(),
                    charter.emeraldCost(), player.experienceLevel, emeralds);
        }

        BlockPos bell = centre.get();
        Result result = Result.OK;
        if (existingAt(player, bell)) {
            result = Result.ALREADY_CHARTERED;
        } else if (player.experienceLevel < charter.requiredLevel()) {
            result = Result.LEVEL_TOO_LOW;
        } else if (emeralds < charter.emeraldCost()) {
            result = Result.NOT_ENOUGH_EMERALDS;
        }
        return new Offer(result, bell, charter.requiredLevel(), charter.xpCost(), charter.emeraldCost(),
                player.experienceLevel, emeralds);
    }

    // A village already inside an existing settlement's radius cannot be chartered again —
    // otherwise a player could stack settlements on one village.
    private static boolean existingAt(ServerPlayer player, BlockPos bell) {
        for (Settlement settlement : SettlementData.get(player.server).all()) {
            if (settlement.dimension() != player.level().dimension()) {
                continue;
            }
            if (settlement.center().distSqr(bell) <= MarketAccess.DEFAULT_RANGE * MarketAccess.DEFAULT_RANGE) {
                return true;
            }
        }
        return false;
    }

    public static Result charter(ServerPlayer player, String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        // No whitespace, ever. Settlement names are the argument every operator command
        // takes, and an unquoted name containing a space breaks them. The client filters
        // this at the keystroke too, but the server must not rely on that.
        if (name.isEmpty() || name.length() > 32 || name.chars().anyMatch(Character::isWhitespace)) {
            return Result.BAD_NAME;
        }

        // Re-quote server-side rather than trusting anything the screen sent.
        Offer offer = quote(player);
        if (!offer.available()) {
            return offer.result();
        }
        SettlementData data = SettlementData.get(player.server);
        if (data.byName(name) != null) {
            return Result.NAME_TAKEN;
        }

        // Charge only after every check has passed, so a refused charter never costs
        // anything. Emeralds first: if that somehow fails, no XP has been taken.
        if (!takeEmeralds(player, offer.emeraldCost())) {
            return Result.NOT_ENOUGH_EMERALDS;
        }
        player.giveExperiencePoints(-offer.xpCost());

        Settlement settlement = data.create(name, player.level().dimension(), offer.centre());
        settlement.setOwner(player.getUUID());
        endow(settlement, player.serverLevel());
        return Result.OK;
    }

    // Everything a settlement needs to be open for business the moment it exists: a clock,
    // coins, goods on the shelf, and something to build.
    //
    // Shared with the operator `/settlement create` path on purpose. That path used to
    // produce a husk — no treasury, no stock, no project — which is not a lesser version
    // of a settlement but a broken one: with no project there is no demand, with no demand
    // every price pins to the floor, and with no coins it cannot buy anyway. An operator
    // spawning a settlement for testing was therefore not testing the same object players
    // get, which is the worst possible property for a debug command to have.
    public static void endow(Settlement settlement, ServerLevel level) {
        long gameTime = level.getServer().overworld().getGameTime();
        settlement.markMaintained(gameTime);

        // Resolved once, from the biome under the bell, and locked in like the name (item
        // 4) — village-type resource production reads this from here on.
        settlement.setVillageType(
                com.thee.the_e.settlement.VillageType.resolve(level, settlement.center()));

        // Bind the colony and give it a ledger, BEFORE anything tries to put goods in it.
        //
        // This is the settlement's store. It is the colony's station ledger, and a ledger is
        // otherwise only created when a caravan station registers — so without this a
        // settlement chartered before its colony had a station would be seeded with nothing,
        // report 0/0 capacity and have no prices. Charter is the right moment because a
        // player is standing here, so the chunk is loaded and the colony is resolvable;
        // everywhere else the binding is read back off the ledger for exactly that reason.
        //
        // Null when no colony claims this ground, which `/settlement create` can produce.
        // Such a settlement holds nothing until one does, and the log below says 0/0 so an
        // operator can see why.
        com.thee.the_e.settlement.SettlementData.get(level.getServer()).bindColony(level.getServer(), settlement);

        // Seed the treasury, or the settlement is born unable to trade at all. A settlement
        // buys with coins it holds; a brand-new one holds none, and coins only enter the
        // world *through* settlements paying players — so with a zero balance there is no
        // path to a first coin for anyone. The founding grant is what breaks that deadlock.
        // NO FOUNDING GRANT (2026-11-20, the user's call: *"settlements do not start with a
        // fund"*). It used to be 60,000 spurs conjured at charter, which made founding a
        // settlement the second-largest faucet in the pack and meant a brand new holding was
        // richer than one that had traded for a week.
        //
        // A settlement now starts at zero and earns by SELLING — to players at its market, and
        // to other colonies by caravan once a road reaches it. Seeded stock below is what it
        // has to sell; the spurs are somebody else's until it does.

        // And seed the shelves, for the mirror of the same reason: a warehouse with nothing
        // in it means every Buy button on the market screen is dead, so a freshly chartered
        // settlement is a place you can sell to but never buy from.
        seedStartingStock(level, settlement, level.getRandom(), gameTime);

        // THERE IS NO PROJECT TO ROLL any more. This used to seed one immediately so a brand
        // new settlement had demand and its prices did not all sit at the floor. The demand
        // signal now comes from the COLONY's open request list, which a real colony generates
        // the moment its Builder wants anything — so a settlement bound to a working colony is
        // alive without `thee` inventing a bill for it.
        //
        // A settlement with NO colony bound has no demand, and that is now the honest answer
        // rather than a problem to paper over: it is a name on a map until somebody builds
        // there. Seeded stock below still gives it something to sell.

        // The settlement's store, which since thee 1.8.0 is the colony's station ledger
        // rather than anything on the Settlement itself. A freshly chartered settlement has
        // no station yet, so this reports 0/0 until one is built — which is accurate, and is
        // the line an operator will look at when wondering why the seeded stock went nowhere.
        final com.thee.the_e.stock.SettlementStock endowStore =
                com.thee.the_e.settlement.SettlementData.get(level.getServer()).stock(settlement);
        DebugLog.log(level.getServer(), DebugLog.Channel.SETTLEMENT, () -> String.format(
                "%s founded - %s spurs, %d goods seeded (%d/%d capacity)",
                settlement.name(),
                DebugLog.spurs(settlement.treasury()), endowStore.contents().size(),
                endowStore.totalStored(), endowStore.capacity()));
    }

    // Stocks a newly chartered settlement's warehouse with a random spread of everything
    // the price table deals in (§6.1). See MarketConfig.StartingStock for why the amounts
    // are derived from value rather than picked per item.
    //
    // Note the consequence for pricing, which is intended rather than incidental: §6.3
    // prices on days of supply, so a settlement that opens well stocked in a good its
    // project does NOT need prices that good near the floor, while the goods on its
    // project bill still pay the ceiling. Before seeding, every row sat at the ceiling
    // purely because every row was at zero — which made the whole market read as
    // uniformly generous and hid the project signal completely.
    static void seedStartingStock(ServerLevel level, Settlement settlement, RandomSource random,
            long gameTime) {
        MarketConfig config = MarketData.config();
        StartingStock stock = config.charter().startingStock();
        // The settlement's actual store. Named `store` because `stock` already names the
        // StartingStock CONFIG in this method, and two things called stock in one scope is
        // how a later edit ends up putting goods into a config object.
        final com.thee.the_e.stock.SettlementStock store =
                com.thee.the_e.settlement.SettlementData.get(level.getServer()).stock(settlement);
        if (stock.valuePerItem() <= 0.0D || stock.maxPerItem() <= 0) {
            return;
        }

        // The store's OWN capacity, not a tier's. Same figure the settlement will actually
        // be bounded by, which is what this fraction was always meant to be a fraction of.
        int budget = (int) Math.floor(store.capacity()
                * Mth.clamp(stock.capacityFraction(), 0.0D, 1.0D));
        if (budget <= 0) {
            return;
        }

        // Eligible goods FIRST, then shuffle, then truncate.
        //
        // The value ceiling is what stops a brand-new Outpost opening with an alternator on
        // the shelf (found in play 2026-08-23). This method has always drawn from the whole
        // curated price table, which was fine while that table was 93 raw materials and is
        // not fine now that it is 317 entries reaching into netherite and Create's late
        // game. A settlement is stocked with what a village stall plausibly holds.
        double ceiling = Math.max(0.0D, stock.maxItemValue());
        List<Item> items = new ArrayList<>();
        for (Map.Entry<Item, MarketConfig.ItemPrice> entry : config.items().entrySet()) {
            double base = entry.getValue().base();
            if (base > 0.0D && (ceiling <= 0.0D || base <= ceiling)) {
                items.add(entry.getKey());
            }
        }
        if (items.isEmpty()) {
            return;
        }
        // Shuffled, then truncated: the shuffle decides WHICH goods this village deals in
        // at all, and the truncation decides how many. Items() is a HashMap whose iteration
        // order is arbitrary but stable within a run, so without the shuffle every village
        // in a world would carry the same subset — the one bias that would defeat the whole
        // point of randomising the assortment.
        for (int i = items.size() - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            items.set(i, items.set(j, items.get(i)));
        }
        items = items.subList(0, stock.goodsCount(items.size(), random));

        int placed = 0;
        for (Item item : items) {
            if (placed >= budget) {
                break;
            }
            double base = config.items().get(item).base();
            if (base <= 0.0D) {
                continue;
            }
            // Log-uniform, so the spread is symmetric in RATIO: a spread of 1.3 means
            // anywhere from 0.27x to 3.7x the nominal value, with under- and over-stocked
            // equally likely. A plain +/- fraction clips at zero on one side and cannot
            // reach far on the other, which is why the first version's assortments all
            // looked the same size.
            double spread = Math.max(0.0D, stock.valueSpread());
            double roll = Math.exp((random.nextDouble() * 2.0D - 1.0D) * spread);
            int amount = (int) Math.round(stock.valuePerItem() / base * roll);
            amount = Math.min(Math.min(amount, stock.maxPerItem()), budget - placed);
            if (amount <= 0) {
                continue;
            }
            // deposit() clamps to the settlement's own remaining capacity and reports what
            // it actually took, so the running total stays honest even if `budget` and the
            // tier capacity disagree.
            store.markFreshIfEmpty(item, gameTime);
            placed += store.deposit(item, amount);
        }
    }

    public static int countEmeralds(ServerPlayer player) {
        int total = 0;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.is(Items.EMERALD)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static boolean takeEmeralds(ServerPlayer player, int amount) {
        if (countEmeralds(player) < amount) {
            return false;
        }
        int remaining = amount;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.is(Items.EMERALD)) {
                continue;
            }
            int taken = Math.min(remaining, stack.getCount());
            stack.shrink(taken);
            inventory.setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
            remaining -= taken;
        }
        inventory.setChanged();
        return remaining == 0;
    }
}
