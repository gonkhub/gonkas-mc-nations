package com.thee.the_e.settlement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;


import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

// One chartered settlement (ECONOMY_DESIGN.md §6).
//
// A SETTLEMENT NO LONGER HOLDS GOODS. It used to carry the item ledger that marketplace
// pricing, courier deposits and growth projects all read and wrote; that store is now the
// colony's caravan-station ledger (stock/StationLedger), reached through
// SettlementData.stock(settlement) and wrapped by stock/SettlementStock.
//
// The reason is the one MINECOLONIES-INTEGRATION.md gives for everything else: two stores for
// one town is the redundancy the whole integration exists to remove. A settlement held stock
// AND a colony held a Warehouse AND, once the station arrived, a third ledger held what could
// be traded. One of the three had to be the answer to "what does this town have", and the
// station ledger is the only one of them that is both global data (so it answers offline) and
// ours to write (so Minecolonies is not fighting us for it).
//
// What a Settlement still is: identity, tier, ownership, treasury, trade pressure,
// reputation, project and vitality. The economic and political identity of a place, with the
// goods somewhere else.
//
// Mutations mark the owning SettlementData dirty through the parent link, so callers
// can hold a Settlement reference and mutate it directly without a save call.
// Implements StockSource so the caravan layer can talk to a settlement ledger and a caravan
// station's ledger through one type. Both are SavedData rather than blocks, so neither needs a
// chunk loaded to be read -- which is what keeps offline caravans possible.
public class Settlement {
    public static final Codec<Settlement> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Settlement::id),
            Codec.STRING.fieldOf("name").forGetter(Settlement::name),
            Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Settlement::dimension),
            BlockPos.CODEC.fieldOf("center").forGetter(Settlement::center),
            UUIDUtil.CODEC.optionalFieldOf("owner").forGetter(Settlement::owner),
            // LEGACY, both of these. They read a pre-1.8.0 save's item ledger and spoilage
            // clock so StationService can hand them to the colony's station ledger the first
            // time a station binds. The getters return the legacy maps, which that migration
            // empties, so a migrated settlement writes {} for both and the fields are gone in
            // practice without a format break.
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                    .optionalFieldOf("inventory", Map.<Item, Integer>of())
                    .forGetter(Settlement::legacyInventory),
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.LONG)
                    .optionalFieldOf("freshness", Map.<Item, Long>of())
                    .forGetter(Settlement::legacyFreshness),
            Codec.LONG.optionalFieldOf("lastMaintainedTick", 0L).forGetter(Settlement::lastMaintainedTick),
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.DOUBLE)
                    .optionalFieldOf("tradePressure", Map.<Item, Double>of()).forGetter(Settlement::tradePressure),
            Codec.LONG.optionalFieldOf("pressureUpdatedTick", 0L).forGetter(Settlement::pressureUpdatedTick),
            BlockPos.CODEC.optionalFieldOf("tradingHall").forGetter(Settlement::tradingHall),
            Codec.LONG.optionalFieldOf("treasury", 0L).forGetter(Settlement::treasury),
            Vitality.CODEC.optionalFieldOf("vitality", Vitality.FRESH).forGetter(Settlement::vitality),
            Extras.CODEC.optionalFieldOf("extras", Extras.EMPTY).forGetter(Settlement::extras),
            // The puppet mayor's state (#121). Flat rather than in Extras: there is room (15 of 16).
            com.thee.the_e.mayor.MayorState.CODEC.optionalFieldOf("mayor")
                    .forGetter(settlement -> Optional.of(settlement.mayor))
    ).apply(instance, Settlement::new));

    // The decaying measures of how a settlement is DOING, as opposed to what it holds.
    // Bundled into one nested record purely because RecordCodecBuilder.group() tops out at
    // sixteen fields — treasury, inventory, project and freshness are deliberately left flat
    // so existing saves keep them unchanged.
    //
    // Used to carry a third figure, `supplyHealth` — removed (second patch, 2026-07-29)
    // along with the rest of the "settlement health" machinery, on the user's explicit
    // instruction to scrap it rather than keep tuning it. Old saves with a stored
    // `supplyHealth` simply have that value ignored on next load; nothing reads the codec
    // field any more.
    //
    // `completionPace` (§6.2, built 2026-07-30) feeds settlement decay/efficiency — see
    // recordProjectCompletion below. Seeded at 1.0 ("on schedule"), NOT 0.0: a settlement
    // that has never finished a project must read as neutral, not as having failed one.
    // That is a deliberate echo of the exact bug §6.4b already found once with "health" —
    // a fresh/idle state must never look identical to a bad one.
    public record Vitality(double tradeActivity, long activityUpdatedTick, double completionPace,
            int projectsCompleted) {
        public static final Vitality FRESH = new Vitality(0.0D, 0L, 1.0D, 0);

        public static final Codec<Vitality> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.optionalFieldOf("tradeActivity", 0.0D).forGetter(Vitality::tradeActivity),
                Codec.LONG.optionalFieldOf("activityUpdatedTick", 0L).forGetter(Vitality::activityUpdatedTick),
                Codec.DOUBLE.optionalFieldOf("completionPace", 1.0D).forGetter(Vitality::completionPace),
                // How many projects this settlement has ever finished. Needed because
                // `completionPace` alone cannot distinguish "never completed one" from
                // "completed one exactly on schedule" — both read 1.0 — and those two must
                // not score the same. See DecayService.efficiency.
                Codec.INT.optionalFieldOf("projectsCompleted", 0).forGetter(Vitality::projectsCompleted)
        ).apply(instance, Vitality::new));
    }

    public Vitality vitality() {
        return new Vitality(tradeActivity, activityUpdatedTick, completionPace, projectsCompleted);
    }

    // Grouped only because RecordCodecBuilder.group() caps at sixteen fields and this class
    // was already at fifteen without it - same reason Vitality exists as its own record.
    // villageType and gearLocker are NOT conceptually related; they are bundled purely for
    // serialization. See the accessor methods below for the real API.
    //
    // `villageType` is the biome category rolled at charter time (item 4) - identity, like
    // the name, and never recomputed afterward even if world generation around it changes.
    // `gearLocker` is item 5's component-preserving side channel: a small list of ACTUAL
    // ItemStacks (enchantments, trims, attribute modifiers, whatever a pack layers on)
    // pulled aside when a player sells gear with something real on it, so a villager (or
    // the settlement's own project) never sees a blank reconstruction of what was sold.
    // `productionItem` is the Township production slot (§6.2a's companion feature, built
    // 2026-07-30). It uses `minecraft:air` as its own "nothing chosen" sentinel — the
    // vanilla-standard convention for "no item" — rather than an Optional, since the item
    // registry codec has no null representation of its own.
    //
    // It used to be accompanied by `expediteCount`/`expediteDay`, which tracked same-day
    // escalating-price expedite purchases. Expedite was cut 2026-08-22; both fields are gone.
    // `patronOrders` (the "blue lines") went the same way on 2026-08-23, and
    // `productionItem` — the Township production slot — on 2026-11-19 with the whole
    // `production/` package. Old saves still carrying any of them load fine, because every
    // field here is optionalFieldOf and an unknown key is simply ignored.
    public record Extras(String villageType, List<ItemStack> gearLocker,
            List<Standing> reputation, List<String> badges,
            long contributionTotal) {
        public static final Extras EMPTY = new Extras("", List.of(),
                List.of(), List.of(), 0L);

        public static final Codec<Extras> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.optionalFieldOf("villageType", "").forGetter(Extras::villageType),
                ItemStack.CODEC.listOf().optionalFieldOf("gearLocker", List.of()).forGetter(Extras::gearLocker),
                // Reputation and the badge history land in Extras for the same unglamorous
                // reason villageType and gearLocker did: Settlement's own codec is at
                // RecordCodecBuilder's sixteen-field ceiling, so anything new has to ride
                // inside an existing group. They are not conceptually related to the rest of
                // this record.
                Standing.CODEC.listOf().optionalFieldOf("reputation", List.of())
                        .forGetter(Extras::reputation),
                Codec.STRING.listOf().optionalFieldOf("badges", List.of()).forGetter(Extras::badges),
                // Every spur of contribution this settlement has ever recorded, INCLUDING
                // contributors since evicted from the 64-entry board. Stored rather than
                // summed from the board on demand, because summing would make everyone
                // else's share jump the moment a small contributor was dropped - the board
                // would rewrite its own history as it filled up.
                Codec.LONG.optionalFieldOf("contributionTotal", 0L).forGetter(Extras::contributionTotal)
        ).apply(instance, Extras::new));
    }

    public Extras extras() {
        return new Extras(villageType, List.copyOf(gearLocker),
                List.copyOf(reputation.values()), List.copyOf(badges),
                contributionTotal);
    }

    // What one contributor has given this settlement, measured in spurs of value.
    //
    // A contributor is a PLAYER or another SETTLEMENT — both are a UUID and a name, so one
    // record serves both, and `settlement` only exists so the board can mark them apart. That
    // matters because most goods arriving at a busy hub come by caravan from its neighbours,
    // not over the counter: a board listing only players would describe a small fraction of
    // who actually supplied the place.
    //
    // One unit throughout, deliberately: selling an on-bill good adds what the settlement paid
    // for it, a completed courier delivery adds the shipment's value, an arriving caravan adds
    // its payment. A leaderboard figure is then self-explanatory without a legend, and there is
    // no weighting to tune between the ways of earning it.
    //
    // The display name is stored alongside the id because the board renders client-side, where
    // a UUID cannot be resolved — the same reason CourierManifest denormalizes its names.
    // TWO figures, not one (2026-08-21). `lifetime` is everything ever contributed here and
    // never decreases; `balance` is what is still unspent. They were a single number until
    // reputation became spendable, at which point sharing one field was a bug waiting to
    // happen: the board ranks by contribution and evicts its SMALLEST entry at the cap, so a
    // player who contributed the most and then spent it would rank as a non-contributor and
    // could be evicted from the board by using the feature that standing exists to buy. The
    // board reads `lifetime`; every price reads `balance`.
    //
    // Persisted key stays "score" for `lifetime` so existing saves keep their board exactly
    // as it stands. `balance` is optional and defaults to -1, which the compact constructor
    // reads as "absent" and backfills from lifetime — an old save's whole contribution
    // becomes spendable, which is the right migration for a figure that was never spent.
    public record Standing(UUID player, String name, long lifetime, long balance, boolean settlement) {
        public Standing {
            if (balance < 0L) {
                balance = lifetime;
            }
        }

        public static final Codec<Standing> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.CODEC.fieldOf("player").forGetter(Standing::player),
                Codec.STRING.fieldOf("name").forGetter(Standing::name),
                Codec.LONG.fieldOf("score").forGetter(Standing::lifetime),
                Codec.LONG.optionalFieldOf("balance", -1L).forGetter(Standing::balance),
                Codec.BOOL.optionalFieldOf("settlement", false).forGetter(Standing::settlement)
        ).apply(instance, Standing::new));
    }

    // Below this magnitude a pressure entry is indistinguishable from baseline and is
    // dropped, so decayed entries do not accumulate in the save file forever.
    private static final double PRESSURE_EPSILON = 1.0e-4D;

    private final UUID id;
    // Chosen once by the player who charters the settlement, then permanently locked
    // (decided 2026-07-26). A settlement's name is its identity — players, Discord chatter
    // and caravan routes all refer to it, so there is deliberately no rename path.
    private final String name;
    private final ResourceKey<Level> dimension;
    private final BlockPos center;
    // LEGACY. Stock a save was carrying before the one-store collapse (thee 1.8.0). Read for
    // exactly one purpose: handing it to the colony's station ledger the first time a station
    // binds to this settlement, in StationService. Emptied by that migration, after which it
    // serializes as {} and the field is gone in practice.
    //
    // Kept rather than deleted outright, unlike productionItem, because dropping it would
    // silently destroy whatever a live world had on its shelves. A removal that loses player
    // goods is not a cleanup.
    private final Map<Item, Integer> legacyInventory = new HashMap<>();
    // Log-space price deviation per item, decaying toward 0 (§6.3 "drifts back toward
    // baseline over time if untraded"). Positive = trading has pushed price above
    // baseline, negative = below.
    private final Map<Item, Double> tradePressure = new HashMap<>();
    // Game tick at which each good last left this settlement — a player buying it or a
    // caravan hauling it out — or, for a good arriving onto an empty shelf, when it
    // arrived. It is the clock behind §6.3d spoilage: stock nobody has wanted for days
    // loses value, so a settlement cannot be used as a free warehouse and dumping goods
    // into a market that does not want them is a losing move rather than a neutral one.
    //
    // Deliberately NOT reset by selling more of something already in stock. Topping up a
    // shelf nobody is buying from is exactly the behaviour this is meant to discourage.
    //
    // LEGACY, for the same reason and with the same lifetime as legacyInventory above: the
    // clock followed the goods onto the station ledger, and this copy exists only to be
    // migrated across so a settlement's stock does not arrive at its new home reading as
    // infinitely stale.
    private final Map<Item, Long> legacyFreshness = new HashMap<>();

    @Nullable
    private UUID owner;
    private long lastMaintainedTick;
    private long pressureUpdatedTick;
    // VESTIGIAL. It held the Villager Overhaul Trading Hall a settlement traded through —
    // the retail shelf in front of its own stock. Villager Overhaul is not in the nations
    // pack, the whole hall layer was deleted on 2026-11-19, and the caravan station is the
    // frontage now (stock/StationLedger).
    //
    // The FIELD and its codec entry stay rather than being dropped, unlike productionItem
    // above, because this one is flat in Settlement's own sixteen-field codec group rather
    // than inside Extras: removing it would shift the group and there is no benefit worth
    // that. Nothing reads it. A save that has one simply carries a dead BlockPos.
    @Nullable
    private BlockPos tradingHall;
    // Coins the settlement can actually pay out, in spurs.
    //
    // Finite on purpose. Principle 2 names "an NPC vendor with infinite budget" as an
    // unattended faucet that must be bounded at the source — a settlement that can always
    // buy is a money printer, and every price the model computes would be meaningless.
    // A settlement that runs dry simply stops buying until it earns more.
    private long treasury;
    // Decaying measure of recent trade volume in spurs, driving how much a settlement is
    // allowed to generate passively. A settlement nobody trades with earns almost nothing.
    private double tradeActivity;
    private long activityUpdatedTick;
    // Smoothed record of how fast this settlement's projects finish relative to their own
    // planned duration (§6.2, built 2026-07-30) — feeds settlement decay/efficiency. An
    // exponential moving average updated only at each project completion (there is no
    // continuous clock like tradeActivity's: between completions there is nothing new to
    // fold in, and letting it drift toward zero on its own would punish a settlement for
    // simply being mid-project, not for anything it did). 1.0 = on schedule, >1 = faster.
    private double completionPace;
    // Count of completed projects. `completionPace` is seeded at 1.0 so a fresh settlement
    // reads as neutral rather than as having failed — but that makes it indistinguishable
    // from a settlement that has finished projects perfectly on time, which is how a dead
    // settlement came to out-score the busiest one on the live server. This is the flag that
    // separates "no evidence" from "good evidence".
    private int projectsCompleted;

    // Biome category rolled at charter time (item 4) - identity, like the name, and never
    // recomputed. Empty on settlements chartered before this existed; production simply
    // treats an unset type as "generic" rather than needing a migration.
    private String villageType;
    // Component-preserving side channel for gear (item 5) - see Extras' own comment for why
    // this exists at all. A SUBSET of what the plain count ledger already accounts for:
    // every stack here was also counted normally at deposit time, so a full locker loses
    // only a specific stack's extra data, never a sale or a settlement's stock figure.
    private final List<ItemStack> gearLocker = new ArrayList<>();
    // Placeholder, same spirit as SettlementTier's capacities - a bound against unbounded
    // list growth, not a tuned balance number.
    private static final int GEAR_LOCKER_CAP = 128;
    // Per-player contribution, in spurs of value. Insertion-ordered so an unchanged
    // leaderboard serializes identically between saves rather than shuffling.
    private final java.util.LinkedHashMap<UUID, Standing> reputation = new java.util.LinkedHashMap<>();
    // One entry per project this settlement has ever finished, holding the tier it was AT
    // when it finished — a settlement that decays keeps the badges it already earned.
    private final List<String> badges = new ArrayList<>();
    // Bounds on save growth, not balance. Reputation is naturally bounded by player count;
    // badges are not, and past a few dozen the strip has nowhere left to draw them anyway.
    private static final int MAX_BADGES = 64;
    private static final int MAX_STANDINGS = 64;
    // Denominator for the board's share-of-contribution figure. See the Extras codec note.
    private long contributionTotal;

    // The puppet mayor's own state (#121). Never null.
    private final com.thee.the_e.mayor.MayorState mayor;

    // Set when this settlement is added to (or loaded into) a store; null while detached.
    @Nullable
    private SettlementData parent;

    Settlement(UUID id, String name, ResourceKey<Level> dimension, BlockPos center,
            Optional<UUID> owner, Map<Item, Integer> legacyInventory, Map<Item, Long> legacyFreshness,
            long lastMaintainedTick,
            Map<Item, Double> tradePressure, long pressureUpdatedTick, Optional<BlockPos> tradingHall,
            long treasury, Vitality vitality,
            Extras extras) {
        this(id, name, dimension, center, owner, legacyInventory, legacyFreshness, lastMaintainedTick,
                tradePressure, pressureUpdatedTick, tradingHall, treasury, vitality, extras, Optional.empty());
    }

    private Settlement(UUID id, String name, ResourceKey<Level> dimension, BlockPos center,
            Optional<UUID> owner, Map<Item, Integer> legacyInventory, Map<Item, Long> legacyFreshness,
            long lastMaintainedTick,
            Map<Item, Double> tradePressure, long pressureUpdatedTick, Optional<BlockPos> tradingHall,
            long treasury, Vitality vitality,
            Extras extras, Optional<com.thee.the_e.mayor.MayorState> mayor) {
        this.mayor = mayor.orElseGet(com.thee.the_e.mayor.MayorState::new);
        this.legacyFreshness.putAll(legacyFreshness);
        this.tradeActivity = vitality.tradeActivity();
        this.activityUpdatedTick = vitality.activityUpdatedTick();
        this.completionPace = vitality.completionPace();
        this.projectsCompleted = vitality.projectsCompleted();
        this.villageType = extras.villageType();
        this.gearLocker.addAll(extras.gearLocker());
        extras.reputation().forEach(entry -> this.reputation.put(entry.player(), entry));
        this.badges.addAll(extras.badges());
        this.contributionTotal = extras.contributionTotal();
        this.tradingHall = tradingHall.orElse(null);
        this.treasury = treasury;
        this.id = id;
        this.name = name;
        this.dimension = dimension;
        this.center = center;
        this.owner = owner.orElse(null);
        this.lastMaintainedTick = lastMaintainedTick;
        this.pressureUpdatedTick = pressureUpdatedTick;
        legacyInventory.forEach((item, count) -> {
            if (count > 0) {
                this.legacyInventory.put(item, count);
            }
        });
        tradePressure.forEach((item, deviation) -> {
            if (Math.abs(deviation) >= PRESSURE_EPSILON) {
                this.tradePressure.put(item, deviation);
            }
        });
    }

    // The puppet mayor's state. Changes to it are saved by calling markMayorDirty.
    public com.thee.the_e.mayor.MayorState mayor() {
        return mayor;
    }

    public void markMayorDirty() {
        markDirty();
    }

    void attach(SettlementData parent) {
        this.parent = parent;
    }

    private void markDirty() {
        if (parent != null) {
            parent.setDirty();
        }
    }

    // For log lines. A caravan failure that cannot say which end it failed at is not worth
    // logging, and a settlement's name is what an operator recognises.
    public String describe() {
        return name;
    }

        public UUID id() {
        return id;
    }

    // Permanent. There is intentionally no setter — see the field declaration.
    public String name() {
        return name;
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    public BlockPos center() {
        return center;
    }

    public ChunkPos chunk() {
        return new ChunkPos(center);
    }

    // TIER IS GONE (2026-11-20, the user's call). It used to be a `thee` ladder bought with
    // spurs, and the one thing it really gated was caravan reach — a mechanic deleted in the
    // same pass, because trade range is now decided by whether a ROAD exists between two
    // colonies, which players have to build anyway.
    //
    // What survives of it is the part worth keeping: the land a colony owns. That is now a
    // function of the TOWN HALL's level, which is Minecolonies' own five-step ladder, earned
    // by hauling real materials to a real builder. See settlement/ClaimService.
    //
    // A save that still carries a "tier" key simply has it ignored.

    // ---- the legacy store, for one migration only ------------------------------------
    //
    // What a pre-1.8.0 save had on its shelves, and when each good last moved. Read by
    // StationService the first time a caravan station binds a colony to this settlement, and
    // emptied in the same breath.
    //
    // Deliberately NOT a general store any more: there is no deposit, no withdraw and no
    // capacity. Anything that wants to move goods goes through
    // SettlementData.stock(settlement). These two exist so that collapsing two stores into
    // one does not throw away whatever was in the one being closed.

    public Map<Item, Integer> legacyInventory() {
        return java.util.Collections.unmodifiableMap(legacyInventory);
    }

    public Map<Item, Long> legacyFreshness() {
        return java.util.Collections.unmodifiableMap(legacyFreshness);
    }

    public boolean hasLegacyStock() {
        return !legacyInventory.isEmpty() || !legacyFreshness.isEmpty();
    }

    // Empties both, after the caller has moved their contents somewhere real.
    //
    // Separate from reading them, and called only once the destination has reported what it
    // accepted, so a migration that cannot complete leaves the old store intact rather than
    // half-moved. Same ordering rule as the station sweep: never clear the source before the
    // destination has confirmed.
    public void clearLegacyStock() {
        legacyInventory.clear();
        legacyFreshness.clear();
        markDirty();
    }

    // Empty when the settlement is unowned — either never claimed, or foreclosed (§6.2).
    public Optional<UUID> owner() {
        return Optional.ofNullable(owner);
    }

    public void setOwner(@Nullable UUID owner) {
        this.owner = owner;
        markDirty();
    }

    public long lastMaintainedTick() {
        return lastMaintainedTick;
    }

    // Resets the decay clock that drives foreclosure (§6.2).
    public void markMaintained(long gameTime) {
        this.lastMaintainedTick = gameTime;
        markDirty();
    }

    // StockSource's name for the same thing. Two names for one map is not ideal, but
    // Raw stored deviations, undecayed. For serialization and inspection only —
    // pricing must go through tradePressure(item, gameTime, halfLife).
    public Map<Item, Double> tradePressure() {
        return java.util.Collections.unmodifiableMap(tradePressure);
    }

    public long pressureUpdatedTick() {
        return pressureUpdatedTick;
    }

    // Always empty on a world chartered since 2026-11-19. See the field.
    public Optional<BlockPos> tradingHall() {
        return Optional.ofNullable(tradingHall);
    }

    public void setTradingHall(@Nullable BlockPos pos) {
        this.tradingHall = pos;
        markDirty();
    }

    // THE BUILD PROJECT IS GONE (2026-11-20, the user's call), along with the whole
    // `project` package: a simulated bill of materials drawn down over days, in a pack whose
    // colonies employ real Builders who fetch real materials through real requests. It was
    // the same redundancy that got `production/` and `village/` deleted before it.
    //
    // Everything the project fed now reads the COLONY'S OWN REQUEST LIST instead:
    //
    //   PricingEngine.onProjectBill  -> ColonyDemand.outstanding   (what a colony is asking for)
    //   CaravanService.billDeficit   -> colonyDeficit              (how short it is)
    //   standing credited on the bill -> credited on a requested good, paid at once
    //
    // That list is the honest version of what the bill was pretending to be, and `thee`
    // already had the reader for it.

    // Daily draw of an item by the active project — the consumption half of §6.3's
    // days-of-supply figure. Zero when nothing is being built, which is what makes an
    // idle settlement a dead market.
    public long treasury() {
        return treasury;
    }

    // Adds to (or with a negative delta, spends from) the treasury. Clamped at zero:
    // a settlement cannot go into debt to buy goods.
    public void addTreasury(long delta) {
        this.treasury = Math.max(0L, this.treasury + delta);
        markDirty();
    }

    public boolean canPay(long spurs) {
        return spurs <= treasury;
    }

    // Recent trade volume in spurs, decayed. Both directions count — a settlement that is
    // busy buying is as alive as one that is busy selling.
    public double tradeActivity(long gameTime, long halfLifeTicks) {
        if (tradeActivity == 0.0D) {
            return 0.0D;
        }
        long elapsed = gameTime - activityUpdatedTick;
        if (elapsed <= 0L || halfLifeTicks <= 0L) {
            return tradeActivity;
        }
        return tradeActivity * Math.pow(0.5D, (double) elapsed / (double) halfLifeTicks);
    }

    public void recordTradeActivity(long spurs, long gameTime, long halfLifeTicks) {
        this.tradeActivity = tradeActivity(gameTime, halfLifeTicks) + Math.max(0L, spurs);
        this.activityUpdatedTick = gameTime;
        markDirty();
    }

    // Smoothed record of build speed (§6.2) — see the field comment. `smoothing` in (0,1]
    // controls how much one project's result moves the average; called once per completed
    // project, from ProjectService, with `paceRatio` already clamped by the caller.
    public double completionPace() {
        return completionPace;
    }

    public int projectsCompleted() {
        return projectsCompleted;
    }

    public void recordProjectCompletion(double paceRatio, double smoothing) {
        this.completionPace += smoothing * (paceRatio - completionPace);
        this.projectsCompleted++;
        markDirty();
    }

    // GONE with the build project. It reported how fast a project was drawing an item down,
    // which is now a question about the COLONY's request rate — ColonyDemand.perDay, which
    // PricingEngine already folds in and which needs a server reference this object does not
    // have. Nothing should ask a Settlement this any more.

    // Decay is applied lazily on read rather than ticked every frame: settlements are
    // sparse and rarely traded, so an exponential computed from elapsed time is both
    // cheaper and exactly equivalent to per-tick decay.
    public double tradePressure(Item item, long gameTime, long halfLifeTicks) {
        double stored = tradePressure.getOrDefault(item, 0.0D);
        return stored == 0.0D ? 0.0D : stored * decayFactor(gameTime, halfLifeTicks);
    }

    public void applyTradePressure(Item item, double delta, long gameTime, long halfLifeTicks) {
        settleDecay(gameTime, halfLifeTicks);
        double next = tradePressure.getOrDefault(item, 0.0D) + delta;
        if (Math.abs(next) < PRESSURE_EPSILON) {
            tradePressure.remove(item);
        } else {
            tradePressure.put(item, next);
        }
        markDirty();
    }

    // Folds elapsed decay into the stored values and resets the clock. Called before a
    // write so the stored numbers stay consistent with a single shared timestamp.
    private void settleDecay(long gameTime, long halfLifeTicks) {
        double factor = decayFactor(gameTime, halfLifeTicks);
        if (factor < 1.0D) {
            tradePressure.replaceAll((item, deviation) -> deviation * factor);
            tradePressure.values().removeIf(deviation -> Math.abs(deviation) < PRESSURE_EPSILON);
        }
        pressureUpdatedTick = gameTime;
    }

    private double decayFactor(long gameTime, long halfLifeTicks) {
        long elapsed = gameTime - pressureUpdatedTick;
        if (elapsed <= 0L || halfLifeTicks <= 0L) {
            return 1.0D;
        }
        return Math.pow(0.5D, (double) elapsed / (double) halfLifeTicks);
    }

    // "Supply health" — a smoothed history of whether a project could actually draw what it
    // was scheduled to — used to live here. REMOVED (second patch, 2026-07-29) on the
    // user's explicit instruction to scrap it, alongside PricingEngine's "days of supply",
    // rather than continue tuning it; it had already been redesigned once (the comment this
    // replaced explained why) and was still reported as too punishing in play.

    // Empty until a village is chartered with a recognised biome category (item 4), or on
    // any settlement chartered before that system existed.
    public String villageType() {
        return villageType;
    }

    // Set once, at charter (CharterService.endow) - never afterward, same as the name.
    public void setVillageType(String villageType) {
        this.villageType = villageType;
        markDirty();
    }


    // Credits a player for contributing `spurs` of value here. Called from the two places a
    // player can actually help a settlement: selling it something its project still wants, and
    // completing a courier shipment at either end.
    public void addReputation(UUID contributor, String name, long spurs, boolean isSettlement) {
        if (contributor == null || spurs <= 0L || contributor.equals(id)) {
            // A settlement never accrues standing with itself — a caravan cannot be its own
            // supplier, and without this guard a relay bridging to its own market would.
            return;
        }
        Standing existing = reputation.get(contributor);
        long lifetime = (existing == null ? 0L : existing.lifetime()) + spurs;
        // Earning raises BOTH figures; only spending separates them.
        long balance = (existing == null ? 0L : existing.balance()) + spurs;
        // Re-put with the CURRENT name so a rename does not strand an old one on the board.
        reputation.put(contributor, new Standing(contributor, name, lifetime, balance, isSettlement));
        // Counted here rather than on the board, so an evicted contributor still occupies
        // its share of the denominator and nobody's percentage inflates when the board
        // trims itself.
        contributionTotal += spurs;
        if (reputation.size() > MAX_STANDINGS) {
            // Drop the smallest contributor rather than the oldest: the board exists to show
            // who did the most, so the entries worth keeping are the large ones. Ranked by
            // LIFETIME, never balance — evicting whoever most recently spent their standing
            // would remove exactly the players using the feature standing exists to buy.
            reputation.values().stream().min(java.util.Comparator.comparingLong(Standing::lifetime))
                    .ifPresent(least -> reputation.remove(least.player()));
        }
        markDirty();
    }

    // Highest first. A copy, so callers can sort or truncate without touching the store.
    public List<Standing> reputation() {
        List<Standing> all = new ArrayList<>(reputation.values());
        all.sort(java.util.Comparator.comparingLong(Standing::lifetime).reversed());
        return all;
    }

    // Routes a BILL-DIRECTED contribution - a player selling something the project wants, a
    // courier delivery landing here, a caravan arriving. It goes into the active project's
    // ledger and waits there for completion rather than paying out now.
    //
    // The no-project fallback is not a nicety: settlements spend real time between projects,
    // and without it every contribution made in that gap would be silently dropped. Service
    // payments that were never tied to a bill (a relay fee, a courier's credit at the origin
    // it hauled FOR) still call addReputation directly - there is no project of theirs for
    // such a payment to wait on.
    public void recordBillContribution(UUID contributor, String name, long spurs, boolean isSettlement) {
        if (contributor == null || spurs <= 0L || contributor.equals(id)) {
            return;
        }
        // PAID AT ONCE, NOT VESTED. Standing used to be held against the active project and
        // released when it completed — a reasonable rule when there was a project to finish.
        // With the project gone there is nothing to vest against and nothing to wait for: you
        // supplied a good the colony had actually requested, and the credit is yours.
        //
        // This also removes the failure mode the vesting scheme carried, where a project that
        // was never completed held a player's whole contribution forever.
        addReputation(contributor, name, spurs, isSettlement);
    }

    // Every spur ever contributed here, evicted contributors included. The denominator for
    // the board's share figure.
    public long contributionTotal() {
        return contributionTotal;
    }

    // This contributor's share of everything ever contributed here, 0..1. Returns 0 rather
    // than dividing by zero at a settlement nobody has supplied yet.
    public double contributionShare(UUID contributor) {
        if (contributionTotal <= 0L) {
            return 0.0D;
        }
        Standing standing = reputation.get(contributor);
        return standing == null ? 0.0D : (double) standing.lifetime() / (double) contributionTotal;
    }

    public double contributionShare(Standing standing) {
        if (contributionTotal <= 0L || standing == null) {
            return 0.0D;
        }
        return (double) standing.lifetime() / (double) contributionTotal;
    }

    // What `contributor` still has left to spend here. The board figure is deliberately NOT
    // this one — see the Standing record comment.
    public long reputationBalance(UUID contributor) {
        Standing standing = reputation.get(contributor);
        return standing == null ? 0L : standing.balance();
    }

    // Deducts from the spendable balance, leaving lifetime untouched. False (and no mutation)
    // when the balance will not cover it, so callers can check-and-charge in one step rather
    // than risking a half-applied purchase.
    public boolean spendReputation(UUID contributor, long amount) {
        if (contributor == null || amount <= 0L) {
            return false;
        }
        Standing standing = reputation.get(contributor);
        if (standing == null || standing.balance() < amount) {
            return false;
        }
        reputation.put(contributor, new Standing(standing.player(), standing.name(),
                standing.lifetime(), standing.balance() - amount, standing.settlement()));
        markDirty();
        return true;
    }

    public List<String> badges() {
        return java.util.Collections.unmodifiableList(badges);
    }

    // One badge per completed project, recording the tier it was finished at.
    public void awardBadge(String tier) {
        badges.add(tier);
        while (badges.size() > MAX_BADGES) {
            badges.remove(0);
        }
        markDirty();
    }

    // Read-only view of the gear locker; mutate via addGear/removeGear so dirty tracking
    // holds, same convention as inventory().
    public List<ItemStack> gearLocker() {
        return java.util.Collections.unmodifiableList(gearLocker);
    }

    // Sets aside a stack carrying real component data (item 5) so it can be handed back out
    // whole later, instead of the item type alone surviving into the plain count ledger.
    // Silently drops it past the cap rather than refusing the sale that is already
    // underway — the unit is still counted normally by the caller, it just will not be
    // retrievable as this specific stack. A copy is stored so the caller's own stack (which
    // is usually about to be shrunk or discarded) is never aliased.
    public void addGear(ItemStack stack) {
        if (gearLocker.size() >= GEAR_LOCKER_CAP || stack.isEmpty()) {
            return;
        }
        gearLocker.add(stack.copy());
        markDirty();
    }

    // Removes and returns the stack at this position, or ItemStack.EMPTY if the index no
    // longer exists (the list changed under the caller since it last read it). Index-based
    // rather than item-based so a caller that already scanned the list for a stack that
    // fits a particular slot removes exactly the one it inspected.
    public ItemStack removeGear(int index) {
        if (index < 0 || index >= gearLocker.size()) {
            return ItemStack.EMPTY;
        }
        ItemStack removed = gearLocker.remove(index);
        markDirty();
        return removed;
    }

}
