package com.thee.the_e.market;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.thee.the_e.theE;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;

// Datapack-defined inputs to the settlement pricing model (ECONOMY_DESIGN.md §6.3).
//
// Kept as data rather than constants so price tuning — which §10 expects to happen
// against observed play in Phase 2 — is a /reload, not a recompile and redeploy.
//
// Note what is deliberately absent:
//   - **Distance from spawn.** §7.2 is explicit that frontier reward scaling is a yield
//     bonus on the ore's own loot table, "not a sale-price multiplier". Never add one.
//   - **Biome/regional bias.** Removed 2026-07-26 with Pillar A. Biome zoning produced a
//     static lookup table players solve in week one and never explained why anyone would
//     concentrate on a few hubs. Regional character now comes from *what each settlement's
//     current project consumes* (§6.4), which is dynamic and creates real trade routes.
//   - **Per-item target stock.** Superseded: what counts as "adequately supplied" now
//     derives from the settlement's actual daily demand, not a hand-set number per item.
public record MarketConfig(Defaults defaults, Treasury treasury, Charter charter, Unlisted unlisted,
        Staleness staleness, Caravans caravans, CaravanStaging caravanStaging,
        CaravanTravel caravanTravel,
        FoodNeeds foodNeeds, Tiers tiers, Nations nations, Sculk sculk,
        SculkTerrain sculkTerrain, SculkPressure sculkPressure,
        SculkStamina sculkStamina, SculkBloom sculkBloom, Invasions invasions,
        Freight freight, Economy economy, Generators generators, Claims claims, Gazette gazette,
        Toasts toasts, Envoys envoys, Festivals festivals, Map<Item, ItemPrice> items) {
    public static final MarketConfig EMPTY = new MarketConfig(Defaults.FALLBACK, Treasury.FALLBACK,
            Charter.FALLBACK, Unlisted.FALLBACK, Staleness.FALLBACK, Caravans.FALLBACK,
            CaravanStaging.FALLBACK, CaravanTravel.FALLBACK, FoodNeeds.FALLBACK, Tiers.FALLBACK,
            Nations.FALLBACK, Sculk.FALLBACK, SculkTerrain.FALLBACK, SculkPressure.FALLBACK,
            SculkStamina.FALLBACK, SculkBloom.FALLBACK,
            Invasions.FALLBACK, Freight.FALLBACK, Economy.FALLBACK, Generators.FALLBACK, Claims.FALLBACK,
            Gazette.FALLBACK, Toasts.FALLBACK, Envoys.FALLBACK, Festivals.FALLBACK, Map.of());

    // The price table is decoded ENTRY BY ENTRY, and an unresolvable item id costs only its
    // own line.
    //
    // `Codec.unboundedMap(...)` — what this used to be — fails the whole map if any single
    // key fails to resolve, and the enclosing `optionalFieldOf(..., Map.of())` then swallows
    // that and substitutes an EMPTY table. One typo, or one item from a mod the pack happens
    // not to include, and every price in the game silently vanishes while the load still
    // logs success. Same failure mode as the project profiles (see ProjectProfiles), and the
    // reason both are lenient now: this table is about to reference items across many mods,
    // none of which are guaranteed present.
    //
    // Encoding is not supported: the table is only ever read from a datapack.
    private static final Codec<Map<Item, ItemPrice>> LENIENT_ITEMS =
            Codec.unboundedMap(Codec.STRING, ItemPrice.CODEC).xmap(
                    raw -> {
                        Map<Item, ItemPrice> parsed = new HashMap<>();
                        raw.forEach((id, price) -> ResourceLocation.read(id)
                                .result()
                                .flatMap(BuiltInRegistries.ITEM::getOptional)
                                .ifPresentOrElse(item -> parsed.put(item, price),
                                        () -> theE.LOGGER.error(
                                                "[{}] price table drops unknown item '{}'", theE.MODID, id)));
                        return Map.copyOf(parsed);
                    },
                    items -> {
                        throw new UnsupportedOperationException("the price table is read-only");
                    });

    // The four sculk sections, bundled ONLY to get under a hard library limit.
    //
    // DataFixerUpper's `group()` takes at most sixteen fields and this config has
    // seventeen. Nothing about the sculk sections belongs together more than any other
    // pair; they were simply the obvious four to fold, since they are already read as a
    // set. This is a MapCodec, so the four keys stay exactly where they were at the top
    // level of the json - no datapack has to change, and nobody editing one ever sees
    // this record exists.
    //
    // Add an eighteenth section and this trick has to be repeated, not extended: fold
    // another related pair the same way rather than growing this one into a junk drawer.
    private record SculkSections(Sculk sculk, SculkTerrain sculkTerrain,
            SculkPressure sculkPressure, SculkStamina sculkStamina,
            SculkBloom sculkBloom) {
    }

    private static final MapCodec<SculkSections> SCULK_SECTIONS =
            RecordCodecBuilder.mapCodec(instance -> instance.group(
                    Sculk.CODEC.optionalFieldOf("sculk", Sculk.FALLBACK)
                            .forGetter(SculkSections::sculk),
                    SculkTerrain.CODEC.optionalFieldOf("sculk_terrain", SculkTerrain.FALLBACK)
                            .forGetter(SculkSections::sculkTerrain),
                    SculkPressure.CODEC.optionalFieldOf("sculk_pressure", SculkPressure.FALLBACK)
                            .forGetter(SculkSections::sculkPressure),
                    SculkStamina.CODEC.optionalFieldOf("sculk_stamina", SculkStamina.FALLBACK)
                            .forGetter(SculkSections::sculkStamina),
                    SculkBloom.CODEC.optionalFieldOf("sculk_bloom", SculkBloom.FALLBACK)
                            .forGetter(SculkSections::sculkBloom)
            ).apply(instance, SculkSections::new));

    // The on/off switches, grouped for the same reason as the sculk sections: the top-level
    // group would otherwise pass 16 fields. Flat in JSON - `economy`, `generators` and `claims`
    // stay top-level keys.
    private record Switches(Economy economy, Generators generators, Claims claims, Gazette gazette, Toasts toasts,
            Envoys envoys, Festivals festivals) {
    }

    private static final MapCodec<Switches> SWITCHES =
            RecordCodecBuilder.mapCodec(instance -> instance.group(
                    Economy.CODEC.optionalFieldOf("economy", Economy.FALLBACK)
                            .forGetter(Switches::economy),
                    Generators.CODEC.optionalFieldOf("generators", Generators.FALLBACK)
                            .forGetter(Switches::generators),
                    Claims.CODEC.optionalFieldOf("claims", Claims.FALLBACK)
                            .forGetter(Switches::claims),
                    Gazette.CODEC.optionalFieldOf("gazette", Gazette.FALLBACK)
                            .forGetter(Switches::gazette),
                    Toasts.CODEC.optionalFieldOf("toasts", Toasts.FALLBACK)
                            .forGetter(Switches::toasts),
                    Envoys.CODEC.optionalFieldOf("envoys", Envoys.FALLBACK)
                            .forGetter(Switches::envoys),
                    Festivals.CODEC.optionalFieldOf("festivals", Festivals.FALLBACK)
                            .forGetter(Switches::festivals)
            ).apply(instance, Switches::new));

    public static final Codec<MarketConfig> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Defaults.CODEC.optionalFieldOf("defaults", Defaults.FALLBACK).forGetter(MarketConfig::defaults),
            Treasury.CODEC.optionalFieldOf("treasury", Treasury.FALLBACK).forGetter(MarketConfig::treasury),
            Charter.CODEC.optionalFieldOf("charter", Charter.FALLBACK).forGetter(MarketConfig::charter),
            Unlisted.CODEC.optionalFieldOf("unlisted", Unlisted.FALLBACK).forGetter(MarketConfig::unlisted),
            Staleness.CODEC.optionalFieldOf("staleness", Staleness.FALLBACK).forGetter(MarketConfig::staleness),
            Caravans.CODEC.optionalFieldOf("caravans", Caravans.FALLBACK).forGetter(MarketConfig::caravans),
            CaravanStaging.CODEC.optionalFieldOf("caravan_staging", CaravanStaging.FALLBACK)
                    .forGetter(MarketConfig::caravanStaging),
            CaravanTravel.CODEC.optionalFieldOf("caravan_travel", CaravanTravel.FALLBACK)
                    .forGetter(MarketConfig::caravanTravel),
            FoodNeeds.CODEC.optionalFieldOf("food_needs", FoodNeeds.FALLBACK)
                    .forGetter(MarketConfig::foodNeeds),
            Tiers.CODEC.optionalFieldOf("tiers", Tiers.FALLBACK).forGetter(MarketConfig::tiers),
            Nations.CODEC.optionalFieldOf("nations", Nations.FALLBACK).forGetter(MarketConfig::nations),
            SCULK_SECTIONS.forGetter(config -> new SculkSections(config.sculk(),
                    config.sculkTerrain(), config.sculkPressure(), config.sculkStamina(),
                    config.sculkBloom())),
            Invasions.CODEC.optionalFieldOf("sculk_invasions", Invasions.FALLBACK)
                    .forGetter(MarketConfig::invasions),
            Freight.CODEC.optionalFieldOf("freight", Freight.FALLBACK).forGetter(MarketConfig::freight),
            SWITCHES.forGetter(config -> new Switches(config.economy(), config.generators(), config.claims(),
                    config.gazette(), config.toasts(), config.envoys(), config.festivals())),
            LENIENT_ITEMS.optionalFieldOf("items", Map.<Item, ItemPrice>of()).forGetter(MarketConfig::items)
    ).apply(instance, (defaults, treasury, charter, unlisted, staleness, caravans,
            caravanStaging, caravanTravel, foodNeeds, tiers, nations, sculk, invasions,
            freight, switches, items) -> new MarketConfig(defaults, treasury, charter, unlisted,
                    staleness, caravans, caravanStaging, caravanTravel, foodNeeds, tiers, nations,
                    sculk.sculk(), sculk.sculkTerrain(), sculk.sculkPressure(),
                    sculk.sculkStamina(), sculk.sculkBloom(), invasions, freight, switches.economy(),
                    switches.generators(), switches.claims(), switches.gazette(), switches.toasts(),
                    switches.envoys(), switches.festivals(), items)));

    // THE MONEY SWITCH (thee 1.47.0, #11). Treasuries and money are SHELVED, not deleted.
    //
    // Why: colonies start with no money and nothing mints it except beating the Sculk, which
    // does almost nothing yet; nobody will have a level-3 town hall to found a nation for a
    // long while; and before this, free trade only existed INSIDE a nation. Put together, two
    // ordinary colonies could not trade at all. The user's call (2026-11-24): run everything
    // on free trade and make nation membership cosmetic until money and nations are revisited.
    //
    // enabled = false (the default) means:
    //   - every pair of colonies trades the way two colonies of one nation always have: no
    //     price, no freight charge, no bridge toll, no treasury check (CaravanService);
    //   - ImperialSupply's "a sister station says what it needs" pass runs across EVERY linked
    //     colony instead of per nation, and the paid trade scans stand down;
    //   - players' coin trade with colonies (the market screen and the Mechanical Broker) is
    //     off, since a colony with no money can neither pay a player nor usefully be paid;
    //   - nation membership changes nothing mechanical: no pooled research, no defence or
    //     research leases, no seat-leader rights inside member colonies. Names, colours and map
    //     borders stay.
    // The Sculk is deliberately left alone (the user's call): its bounty still lands in a
    // treasury, it just has nothing to buy.
    //
    // enabled = true restores every one of those paths exactly as they were. Each guarded site
    // reads Economy.enabled() (market/Economy), so `grep Economy.` finds them all.
    //
    // MONEY CAME BACK (thee 1.50.0, gonkhub/gonkas-mc-nations#32) WITHOUT THE NATIONS. The trade
    // network rework turned `enabled` on again, but the user only asked for treasuries and
    // paying for goods; nothing reopened the 1.47.0 decision that nation membership is cosmetic.
    // So the nation mechanics that used to ride on this one switch (free trade inside a nation,
    // ImperialSupply, `/nation lease`, seat rights) now have their own, `nations`, default false.
    //
    // WHERE MONEY COMES FROM, the user's choice of 2026-11-26 ("grant + need-backed mint"):
    //   - founding_grant: paid ONCE to every colony with a caravan station, existing ones
    //     included, so trade can start on day one. Sized at about 2,000 building blocks.
    //   - mint_fraction: new money, paid to the SELLER on top of the price when a shipment
    //     reaches its buyer. Every paid shipment the scan makes answers an open Minecolonies
    //     request (bestMove matches on colonyDeficit only), so this is "money is minted when
    //     goods meet a real need". Capped at mint_daily_cap per seller per day.
    //   - market_fee: the sink. That share of every goods payment is never credited to anyone.
    // No passive income: 1.24.0 removed it as an AFK tap and that ruling stands.
    //
    // transit_fee is the share of the goods price each colony a multi-hop shipment passes
    // through earns for carrying it on (caravan/TradeNetwork). Paid by the buyer, so a transfer,
    // not a mint.
    //
    // THE COUNTER (thee 1.65.0, #113; caravan/Counter), the user's rulings of 2026-12-12:
    //   - counter_budget: what a colony will spend a day buying from players who walk up, until
    //     its owner sets a figure of their own in the station window. Zero closes every counter
    //     whose owner has not.
    //   - counter_margin: taken off the price of goods some colony on the network is asking for.
    //   - counter_margin_unwanted: taken off everything else. This is the junk filter: goods
    //     nobody asked for pay next to nothing, so the budget goes on what the world needs.
    //
    // THE MECHANICAL BROKER (thee 1.68.0, #111). It came back with `enabled` in 1.50.0 as a side
    // effect, while the record still called it shelved. The user's ruling, 2026-12-12: it stays -
    // it is to be the way into the economy for a player with no colony, after a rework. `broker`
    // makes that a setting of its own: true with money on, the Brokers trade; false stops every
    // one of them and touches nothing else.
    public record Economy(boolean enabled, boolean nations, long foundingGrant, double mintFraction,
            long mintDailyCap, double marketFee, double transitFee, long counterBudget, double counterMargin,
            double counterMarginUnwanted, boolean broker) {
        public static final Economy FALLBACK = new Economy(false, false, 25_000L, 0.20D, 5_000L, 0.05D, 0.03D,
                2_500L, 0.10D, 0.90D, true);

        public static final Codec<Economy> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Economy::enabled),
                Codec.BOOL.optionalFieldOf("nations", FALLBACK.nations).forGetter(Economy::nations),
                Codec.LONG.optionalFieldOf("founding_grant", FALLBACK.foundingGrant).forGetter(Economy::foundingGrant),
                Codec.DOUBLE.optionalFieldOf("mint_fraction", FALLBACK.mintFraction).forGetter(Economy::mintFraction),
                Codec.LONG.optionalFieldOf("mint_daily_cap", FALLBACK.mintDailyCap).forGetter(Economy::mintDailyCap),
                Codec.DOUBLE.optionalFieldOf("market_fee", FALLBACK.marketFee).forGetter(Economy::marketFee),
                Codec.DOUBLE.optionalFieldOf("transit_fee", FALLBACK.transitFee).forGetter(Economy::transitFee),
                Codec.LONG.optionalFieldOf("counter_budget", FALLBACK.counterBudget).forGetter(Economy::counterBudget),
                Codec.DOUBLE.optionalFieldOf("counter_margin", FALLBACK.counterMargin)
                        .forGetter(Economy::counterMargin),
                Codec.DOUBLE.optionalFieldOf("counter_margin_unwanted", FALLBACK.counterMarginUnwanted)
                        .forGetter(Economy::counterMarginUnwanted),
                Codec.BOOL.optionalFieldOf("broker", FALLBACK.broker).forGetter(Economy::broker)
        ).apply(instance, Economy::new));
    }

    // WHAT A CLAIM STOPS (thee 1.67.0, gonkhub/gonkas-mc-nations#110). Hands and explosions are
    // Minecolonies' own settings. Fire was nobody's: `fireproof` keeps it from burning or spreading
    // on claimed ground (settlement/Claims, mixin/FireBlockClaimMixin). True by default - it is one
    // of the things a claim is for - and here so it can be turned off with a /reload if it ever
    // gets in the way.
    //
    // THE OUTPOST (thee 1.72.0, #116; outpost/Outposts), the user's rulings of 2026-12-12:
    //   - outpost_radius_chunks: how far an outpost's claim reaches from the chunk its block is
    //     in. 2 is a square of 5x5 chunks, 80 blocks across.
    //   - outpost_spacing_blocks: an outpost may not be placed nearer than this to another
    //     outpost or to a colony's borders.
    //   - outpost_price_step: what each outpost costs to place, in spurs, for every outpost the
    //     player already holds. The first is free; there is no cap. Nobody receives it.
    // outpostRoadRange (1.72.0, #116): an outpost whose block stands within this many blocks of a
    // signposted road is on that road (the user's ruling, 2026-12-12: "being near a road is
    // enough"). Measured on the ground to the line between signs. The number is this pack's own;
    // 96 reaches a road run along the edge of the 5x5-chunk claim, where a stranger can sign.
    //
    // FRONTIER CAMPS (1.73.0, #130; outpost/Outposts.camp): an overworld outpost whose block stands
    // frontier_camp_distance blocks or more from x=0, z=0 - atlas's first frontier line, measured
    // as atlas measures it - is a frontier camp. It does not count toward outpost_price_step, it
    // is on a road within frontier_camp_road_range instead of outpost_road_range, and everyone's
    // world map shows it with its distance. Zero or less makes no outpost a camp.
    //
    // STANDING COLONIES (1.72.0, #121; settlement/StandingColonies). wake_villages: a village
    // Minecolonies generated is made a colony with no mayor when a player comes within
    // wake_range blocks of its town hall. Off, such a village stays as Minecolonies left it,
    // asleep until a player claims it the Minecolonies way. Both numbers are this pack's own.
    //
    // BORDERS (1.72.0, #110; settlement/ClaimBorders): what reaches into a claim from outside it -
    // a Big Cannons shell, a bucket, flowing water and lava, a dispenser, a schematicannon, a
    // contraption, a drill or saw, a felled tree, Alex's Caves' nuke - stops at the border. True by
    // default; here so a /reload can turn it off if one of those hooks ever misbehaves.
    public record Claims(boolean fireproof, int outpostRadiusChunks, int outpostSpacingBlocks,
            long outpostPriceStep, int outpostRoadRange, boolean wakeVillages, int wakeRange,
            boolean borders, int frontierCampDistance, int frontierCampRoadRange) {
        public static final Claims FALLBACK = new Claims(true, 2, 512, 2_500L, 96, true, 64, true, 30_000, 192);

        public static final Codec<Claims> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("fireproof", FALLBACK.fireproof).forGetter(Claims::fireproof),
                Codec.INT.optionalFieldOf("outpost_radius_chunks", FALLBACK.outpostRadiusChunks)
                        .forGetter(Claims::outpostRadiusChunks),
                Codec.INT.optionalFieldOf("outpost_spacing_blocks", FALLBACK.outpostSpacingBlocks)
                        .forGetter(Claims::outpostSpacingBlocks),
                Codec.LONG.optionalFieldOf("outpost_price_step", FALLBACK.outpostPriceStep)
                        .forGetter(Claims::outpostPriceStep),
                Codec.INT.optionalFieldOf("outpost_road_range", FALLBACK.outpostRoadRange)
                        .forGetter(Claims::outpostRoadRange),
                Codec.BOOL.optionalFieldOf("wake_villages", FALLBACK.wakeVillages)
                        .forGetter(Claims::wakeVillages),
                Codec.INT.optionalFieldOf("wake_range", FALLBACK.wakeRange).forGetter(Claims::wakeRange),
                Codec.BOOL.optionalFieldOf("borders", FALLBACK.borders).forGetter(Claims::borders),
                Codec.INT.optionalFieldOf("frontier_camp_distance", FALLBACK.frontierCampDistance)
                        .forGetter(Claims::frontierCampDistance),
                Codec.INT.optionalFieldOf("frontier_camp_road_range", FALLBACK.frontierCampRoadRange)
                        .forGetter(Claims::frontierCampRoadRange)
        ).apply(instance, Claims::new));
    }

    // THE GAZETTE (thee 1.73.0, gonkhub/gonkas-mc-nations#126; gazette/Gazette): a short dispatch
    // to everyone online at each dawn about what happened in the world the day before, and a road,
    // sea lane or railway announced the first time it joins two places. True by default; false
    // stops every message and the day's record, with a /reload. Routes that open while it is off
    // are still remembered, silently, so turning it back on does not announce a backlog.
    public record Gazette(boolean enabled) {
        public static final Gazette FALLBACK = new Gazette(true);

        public static final Codec<Gazette> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Gazette::enabled)
        ).apply(instance, Gazette::new));
    }

    // TOASTS (thee 1.73.0, gonkhub/gonkas-mc-nations#129; brewing/Toasts): players who finish a
    // tavern drink close together and close in time all get Fellowship. True by default; false
    // stops it with a /reload. A Fellowship already running is left to run out.
    public record Toasts(boolean enabled) {
        public static final Toasts FALLBACK = new Toasts(true);

        public static final Codec<Toasts> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Toasts::enabled)
        ).apply(instance, Toasts::new));
    }

    // ENVOYS (thee 1.73.0, gonkhub/gonkas-mc-nations#131; mayor/Envoys): a colony that runs itself
    // sends the nearest player colony it can reach a gift from its surplus, at most once every
    // `every_days` game days. True by default; false stops new gifts with a /reload (gifts already
    // on the road still arrive).
    public record Envoys(boolean enabled, int everyDays) {
        public static final Envoys FALLBACK = new Envoys(true, 7);

        public static final Codec<Envoys> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Envoys::enabled),
                Codec.INT.optionalFieldOf("every_days", FALLBACK.everyDays).forGetter(Envoys::everyDays)
        ).apply(instance, Envoys::new));
    }

    // FESTIVALS (thee 1.73.0, gonkhub/gonkas-mc-nations#133; mayor/Festivals): a colony whose Town
    // Hall reaches a new level holds a fair for one game day, and its counter pays `bonus` more
    // (0.10 = a tenth) out of its own bank and its own daily budget. True by default; false stops
    // new fairs and the bonus with a /reload.
    public record Festivals(boolean enabled, double bonus) {
        public static final Festivals FALLBACK = new Festivals(true, 0.10D);

        public static final Codec<Festivals> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Festivals::enabled),
                Codec.DOUBLE.optionalFieldOf("bonus", FALLBACK.bonus).forGetter(Festivals::bonus)
        ).apply(instance, Festivals::new));
    }

    // THE GENERATOR SWITCH (thee 1.49.0, gonkhub/gonkas-mc-nations#31). Inert cobblestone is
    // SHELVED, not deleted.
    //
    // inert = true is the old behaviour (faucet/FaucetInterception): a lava+water generator makes
    // thee:inert_cobblestone / thee:inert_stone instead of the real blocks, so an unattended
    // generator cannot be refined into ores. In play it cost more than it saved. Builders refused
    // it until omnifix 1.8.0 special-cased them, crafting refused it until a KubeJS audit of 141
    // recipes let most of it back in, and each fix opened the next question about what else should
    // or should not take it. The user's call (2026-11-26): shelve it, generators make normal blocks.
    //
    // inert = false (the default) leaves the produced block alone. The inert blocks stay
    // REGISTERED on purpose: worlds already hold them, and unregistering a block turns every
    // placed one into air and every stack into nothing. The pack converts leftovers back 1:1
    // (kubejs inert_shelved.js), which is harmless while generators make the real thing anyway.
    //
    // Read at the moment lava meets water, so flipping it is a /reload, not a restart.
    public record Generators(boolean inert) {
        public static final Generators FALLBACK = new Generators(false);

        public static final Codec<Generators> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("inert", FALLBACK.inert).forGetter(Generators::inert)
        ).apply(instance, Generators::new));
    }

    // Rail freight (freight/FreightService, thee 1.42.0): trade carried as real cargo on players'
    // Create trains, loaded and unloaded by thee at colony platforms.
    //
    // check_interval_ticks: how often stopped trains are looked at. A train dwells at a station
    //   for at least a few seconds under any schedule condition, so 20 catches every stop.
    // waiting_expiry_days: a consignment no train has picked up by then is returned to the
    //   origin's shelf and the buyer refunded.
    // aboard_expiry_days: goods still aboard after this long (the schedule stopped visiting the
    //   destination) are written off and the buyer refunded; the goods stay on the train.
    //
    // VESSEL FREIGHT (thee 1.46.0), the water and land links: the same consignments carried by
    // players' Sable vehicles - Create Aeronautics boats and airships, Offroad carts.
    // vessels: on/off. Needs Sable; without it this is ignored.
    // vessel_dock_range: how close (blocks) a vessel must sit to a caravan-station hut to be
    //   docked at that colony.
    // vessel_max_speed: blocks/second; a vessel moving faster than this is under way, not docked.
    // vessel_route_days: a ship that has docked at both ends within this many days SERVES the
    //   pair, so goods for it wait for ships even where a road also exists.
    //
    // WATER ROUTES (thee 1.47.0, #9): two colonies are linked by water when each has a DOCK (a
    // built fisherman's hut) and the docks are on one continuous body of water (a cached survey,
    // freight/WaterRoutes). Only ships carry water freight; airships and carts link nothing.
    // water_route_max_blocks: docks further apart than this are never surveyed or linked.
    // water_survey_chunks: unloaded (but generated) chunks a survey may read from disk per check.
    // Goods on a water route leave on the origin's own NPC boat as soon as it is provisioned
    //   (caravan_staging.ticks_per_provision); a player's ship docking first may take them. A
    //   pair with a railway too waits for a train instead.
    // boat_ticks_per_block: an NPC boat's speed along the surveyed water path.
    public record Freight(boolean enabled, int checkIntervalTicks, double waitingExpiryDays,
            double aboardExpiryDays, boolean vessels, int vesselDockRange, double vesselMaxSpeed,
            double vesselRouteDays, int waterRouteMaxBlocks, int waterSurveyChunks, double boatTicksPerBlock) {
        public static final Freight FALLBACK = new Freight(true, 20, 3.0D, 5.0D, true, 24, 0.5D, 7.0D,
                25000, 8, 4.0D);

        public static final Codec<Freight> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Freight::enabled),
                Codec.INT.optionalFieldOf("check_interval_ticks", FALLBACK.checkIntervalTicks)
                        .forGetter(Freight::checkIntervalTicks),
                Codec.DOUBLE.optionalFieldOf("waiting_expiry_days", FALLBACK.waitingExpiryDays)
                        .forGetter(Freight::waitingExpiryDays),
                Codec.DOUBLE.optionalFieldOf("aboard_expiry_days", FALLBACK.aboardExpiryDays)
                        .forGetter(Freight::aboardExpiryDays),
                Codec.BOOL.optionalFieldOf("vessels", FALLBACK.vessels).forGetter(Freight::vessels),
                Codec.INT.optionalFieldOf("vessel_dock_range", FALLBACK.vesselDockRange)
                        .forGetter(Freight::vesselDockRange),
                Codec.DOUBLE.optionalFieldOf("vessel_max_speed", FALLBACK.vesselMaxSpeed)
                        .forGetter(Freight::vesselMaxSpeed),
                Codec.DOUBLE.optionalFieldOf("vessel_route_days", FALLBACK.vesselRouteDays)
                        .forGetter(Freight::vesselRouteDays),
                Codec.INT.optionalFieldOf("water_route_max_blocks", FALLBACK.waterRouteMaxBlocks)
                        .forGetter(Freight::waterRouteMaxBlocks),
                Codec.INT.optionalFieldOf("water_survey_chunks", FALLBACK.waterSurveyChunks)
                        .forGetter(Freight::waterSurveyChunks),
                Codec.DOUBLE.optionalFieldOf("boat_ticks_per_block", FALLBACK.boatTicksPerBlock)
                        .forGetter(Freight::boatTicksPerBlock)
        ).apply(instance, Freight::new));
    }

    // What it costs a PLAYER, in coins, to advance a settlement a tier (§6.1).
    //
    // Paid by the player out of pocket, not from the settlement's treasury, and that is the
    // entire point. §11.3 called the tier cost "the anti-saturation sink the whole tier
    // ladder exists for", and §6.4c found the deeper problem it solves: spurs had almost no
    // use, so money nobody needs makes every free alternative look obviously correct. A
    // settlement paying for its own upgrade would sink coins too, but would give players no
    // reason whatsoever to want them.
    //
    // Keyed by the tier being upgraded FROM. Roughly two full project deliveries' worth at
    // each step, so it is a real investment rather than a formality.
    //
    // Four steps now, not two (second patch, 2026-07-29 — five-tier expansion). Each
    // individual step is smaller than the old two-tier jumps (the user's explicit ask), but
    // the TOTAL cost outpost -> township rose from 750,000 to 1,280,000 — deliberately, not
    // an oversight: two whole extra tiers of real, tangible benefit (capacity, caravan
    // reach, income) now sit on the path, and §6.4c is explicit that the tier ladder is the
    // sink spurs are FOR, so a bigger total is the ladder doing its job better, not worse.
     // Per-level tables for a settlement's colony. ONE ENTRY LEFT: the border.
    //
    // This record used to be the tier ladder's prices — `upgrade_cost`, described in its own
    // config comment as *"the anti-saturation sink the tier ladder exists for, and the reason
    // players want spurs at all"*. Tier is gone (2026-11-20) and so is the paid upgrade, which
    // leaves the pack with no large spur sink. Flagged here rather than buried: that is an
    // open design question.
    public record Tiers(Map<String, Integer> claimRadius) {
        public static final Tiers FALLBACK = new Tiers(
                // THE COLONY'S BORDER, IN CHUNKS, BY TOWN HALL LEVEL.
                //
                // MINECOLONIES-INTEGRATION.md resolved the two-borders conflict this way:
                // *"there is one border, and `thee` sets it… `thee` writes the colony's size
                // rather than drawing its own ring."* These are those numbers — keyed to the
                // TOWN HALL rather than to the settlement tier that document named, because
                // the tier was bought with coins and a town hall is built.
                //
                // Minecolonies already does this in miniature: `BuildingTownHall.getClaimRadius`
                // gives 1 chunk at level 1 and about 4 at level 5, plus 1-2 per other building.
                // So upgrading your settlement IS upgrading your town hall, in Minecolonies' own
                // GUI; `thee` only makes the numbers mean something at a national scale.
                //
                // LEVEL 1 IS 4 ON PURPOSE: that is Minecolonies' own `initialColonySize`, so a
                // colony that has only just started gets exactly the border Minecolonies would
                // have given it and nothing changes retroactively on an existing world. Level 0
                // — no colony bound, or no town hall built — gets nothing at all.
                //
                // LEVEL 5 IS 16, under Minecolonies' `maxColonySize = 20`, which leaves room
                // for building claims to push past the ring without this looking like a cap.
                // Note `minColonyDistance = 8`: a level-5 ring WILL reach a neighbour, which is
                // why ClaimService never takes an owned chunk and borders end up decided by who
                // got there first.
                Map.of(
                "0", 0,
                "1", 4,
                "2", 6,
                "3", 8,
                "4", 12,
                "5", 16));

        public static final Codec<Tiers> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.unboundedMap(Codec.STRING, Codec.INT).optionalFieldOf("claim_radius", FALLBACK.claimRadius)
                        .forGetter(Tiers::claimRadius)
        ).apply(instance, Tiers::new));

        // Chunks from the town hall this colony may claim, by TOWN HALL LEVEL. -1 means
        // "leave it alone", which is what an unknown level gets: a missing config entry must
        // never silently shrink a border to zero.
        public int radiusFor(int townHallLevel) {
            return claimRadius.getOrDefault(Integer.toString(townHallLevel), -1);
        }

        // UPGRADE COSTS ARE GONE, with the tier they priced. A tier is no longer something a
        // player buys; the thing it really gated — the colony's border — now follows the TOWN
        // HALL's level, which is bought in blueprints and hauled materials through
        // Minecolonies' own build system.
        //
        // WORTH FLAGGING RATHER THAN BURYING: that leaves the pack with NO LARGE SPUR SINK.
        // `upgrade_cost` was it, by its own description — *"the anti-saturation sink the tier
        // ladder exists for, and the reason players want spurs at all"*. It was charged for
        // exactly one increment. Whatever replaces it is an open design question, not an
        // oversight.
    }


    // The famine price (market/Famine). Since 1.41.0 it reads Minecolonies' own citizen
    // saturation instead of a larder simulation; the old keys (per_resident_per_day,
    // min_residents, stock_target_days, comfort_days) are ignored if a datapack still has them.
    //
    // comfort_saturation: a citizen at or above this is fed. 10 is Minecolonies'
    // AVERAGE_SATURATION; its citizens go looking for food below LOW_SATURATION (6).
    // max_price_multiplier: the price of food when every citizen is at zero saturation.
    public record FoodNeeds(boolean enabled, double comfortSaturation, double maxPriceMultiplier) {
        public static final FoodNeeds FALLBACK = new FoodNeeds(true, 10.0D, 6.0D);

        public static final Codec<FoodNeeds> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(FoodNeeds::enabled),
                Codec.DOUBLE.optionalFieldOf("comfort_saturation", FALLBACK.comfortSaturation)
                        .forGetter(FoodNeeds::comfortSaturation),
                Codec.DOUBLE.optionalFieldOf("max_price_multiplier", FALLBACK.maxPriceMultiplier)
                        .forGetter(FoodNeeds::maxPriceMultiplier)
        ).apply(instance, FoodNeeds::new));
    }

    // Settlement-to-settlement trade (§6.6).
    //
    // Caravans used to exist only as an operator command — nothing in the game ever started
    // one — so two settlements could sit next to each other for days, one drowning in logs
    // and the other stalled for want of them, and never trade. This block drives the scan
    // that fixes that.
    //
    // **Tier SCALES the capability rather than gating it** (revised 2026-07-29). The
    // original design let only a Township organise a route at all, on the reasoning that
    // this made tier investment worthwhile — but that was written while upgrades were free,
    // and they now cost 750,000 spurs to reach Township. The gate turned the entire caravan
    // system into dead content until very late, and inverted §6.1's own logic: trade routes
    // are what CREATE hubs, so requiring hub status to get routes means you must already be
    // the thing the routes were supposed to make you. Reported from play as two
    // Settlement-tier towns 600 blocks apart, one holding hundreds of birch logs and the
    // other stalled needing them, that never traded.
    //
    // Scaling keeps the investment meaningful — a Township reaches twenty-five times
    // further and carries eight times more — while leaving the half worth playing to
    // players: NPC caravans handle local trickles, long-haul and bulk stay a courier's
    // job (§6.5).
    //
    // There is deliberately NO cap on how many routes a settlement may run. RANGE is
    // already the binding constraint: village structures generate roughly every 544
    // blocks, so an Outpost's 1,000 covers a handful of sites and far fewer *chartered*
    // ones, since each charter costs 64 emeralds and level 30. A route cap on top of that
    // is a second limiter that bites only in the rare case it was never meant to govern.
    // The scan simply runs until no surplus-to-deficit match clears `minLoad`, which is
    // self-terminating because every dispatch consumes the surplus that justified it.
    //
    // Surplus and deficit are both measured against the SAME "adequate" figure the price
    // model uses (demandPerDay x targetDays), so a caravan moves goods for exactly the
    // reason the prices are already saying it should. `surplusFactor` above adequate is
    // spare; `deficitFactor` below it is short. The gap between them is deliberate
    // hysteresis: without it a pair of settlements either side of the line would ship the
    // same crate back and forth forever.
    // NO `range` ANY MORE. Trade reach used to be a radius per tier, 1,000 blocks at outpost
    // out to 1,000,000 at township, and it was the main thing `SettlementTier` existed for.
    // Both are gone (2026-11-20): two settlements trade when a ROAD or a RAIL LINE joins them,
    // which is infrastructure somebody built rather than a number somebody bought. See
    // CaravanService.linkedDirectly.
    //
    // `maxLoad` survives, re-keyed from tier name to TOWN HALL LEVEL ("0".."5"), because how
    // much a place can move per shipment is a real question and a developed colony should
    // answer it differently from a hamlet.
    public record Caravans(int scanIntervalTicks,
            Map<String, Integer> maxLoad, double surplusFactor, double deficitFactor, int minLoad,
            double relayFeeFraction, int maxRelayPerScan,
            double bulkLoadMultiplier, int bulkMinDistance,
            int merchantMinLevel, double merchantReserveFraction, double merchantMinMargin,
            int railStationRange, int smallOrderWaitTicks, double routeHoldDays) {
        // smallOrderWaitTicks and routeHoldDays: thee 1.50.0 (#32). A load under min_load leaves
        // only once its order has waited this long (a game day), so a colony short one carrot gets
        // it eventually without a caravan per carrot. routeHoldDays is how long goods of a routed
        // sale may sit at a colony with no way onward before they go back to the seller.
        // Five tiers now, not three (second patch, 2026-07-29). HAMLET and TOWN interpolate
        // geometrically between their neighbours' ORIGINAL values, same as everywhere else
        // in this expansion — except TOWNSHIP's range, which is a deliberate, non-geometric
        // jump to 1,000,000 on the user's explicit request ("unironically trade with the
        // entire server"). That is why TOWN was interpolated against the OLD township range
        // (25,000), not the new one — interpolating against 1,000,000 would have put TOWN's
        // range at ~70,000, comfortably past CaravanService's CROSS_DIMENSION_DISTANCE
        // (12,000) and accidentally handed cross-dimension trade to a tier below the top,
        // which is exactly the exclusivity that constant exists to protect. TOWNSHIP's own
        // 1,000,000 clears that same distance by two orders of magnitude, so cross-dimension
        // trade stays exactly as exclusive as it already was.
        public static final Caravans FALLBACK = new Caravans(6000,
                // Per-shipment ceiling by TOWN HALL LEVEL. The five tiers' numbers, moved
                // across one for one; level 0 ships nothing, which is how a settlement with
                // no colony or no town hall is excluded from the scan entirely.
                Map.of("0", 0, "1", 64, "2", 111, "3", 192, "4", 313, "5", 512),
                1.5D, 0.75D, 32, 0.12D, 3, 4.0D, 3000,
                // Reselling needs a level-4 town hall, which is where "town" sat in the tier
                // list this replaces.
                4, 0.5D, 0.2D, 24, 24_000, 3.0D);

        private static final Codec<Map<String, Integer>> TIERED =
                Codec.unboundedMap(Codec.STRING, Codec.INT);

        public static final Codec<Caravans> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.optionalFieldOf("scan_interval_ticks", FALLBACK.scanIntervalTicks)
                        .forGetter(Caravans::scanIntervalTicks),
                TIERED.optionalFieldOf("max_load", FALLBACK.maxLoad).forGetter(Caravans::maxLoad),
                Codec.DOUBLE.optionalFieldOf("surplus_factor", FALLBACK.surplusFactor)
                        .forGetter(Caravans::surplusFactor),
                Codec.DOUBLE.optionalFieldOf("deficit_factor", FALLBACK.deficitFactor)
                        .forGetter(Caravans::deficitFactor),
                Codec.INT.optionalFieldOf("min_load", FALLBACK.minLoad).forGetter(Caravans::minLoad),
                // The bridging mechanic: a settlement neither end of a shipment can directly
                // reach still moves goods between them if some third settlement is in range
                // of both. The bridge never buys the goods for itself - it takes a cut of the
                // sale for providing the route, taken from the BUYER on top of the goods'
                // price (a toll for reach, not a markup on the goods themselves). Townships
                // end up the natural bridge purely because their reach is largest, which is
                // the "very rewarding for townships" property without a hard-coded tier gate.
                Codec.DOUBLE.optionalFieldOf("relay_fee_fraction", FALLBACK.relayFeeFraction)
                        .forGetter(Caravans::relayFeeFraction),
                // Bounds the O(settlements^3) bridge search (every pair x every candidate
                // bridge) to a trickle per scan, same reasoning as the one-caravan-per-hub
                // cap on the direct scan: real routes, not a flood the moment two distant
                // settlements happen to share a bridge.
                Codec.INT.optionalFieldOf("max_relay_per_scan", FALLBACK.maxRelayPerScan)
                        .forGetter(Caravans::maxRelayPerScan),
                // Long-haul consignments (built 2026-08-21). Past `bulk_min_distance` a match
                // may be up to this multiple of the initiator's ordinary `max_load`. The point
                // is a reason to fly a hauler: short routes stay a steady trickle, long ones
                // become genuinely large single shipments worth crossing a continent for.
                //
                // It is bounded by exactly what already bounded an ordinary match - the
                // origin's surplus and the destination's deficit - so this raises a CEILING
                // and never manufactures demand. A settlement with nothing spare still ships
                // nothing, however far away the buyer is.
                Codec.DOUBLE.optionalFieldOf("bulk_load_multiplier", FALLBACK.bulkLoadMultiplier)
                        .forGetter(Caravans::bulkLoadMultiplier),
                Codec.INT.optionalFieldOf("bulk_min_distance", FALLBACK.bulkMinDistance)
                        .forGetter(Caravans::bulkMinDistance),
                // ---- Merchant resale (broker.BrokerTradeService, CaravanService.resaleDemand)
                //
                // A settlement buying goods it does NOT need, off a Mechanical Broker, purely
                // because somewhere it can reach is short of them — and reselling at a margin.
                // This is the one place in the economy where a settlement spends treasury on a
                // bet rather than on a need, so all three knobs below exist to bound the bet.
                //
                // Which tiers may do it at all. Town and Township by default: they are the
                // tiers with the treasury and the consignment size (max_load 313/512, far more
                // under bulk) to run a trading business, and it keeps the hub-and-spoke shape
                // the rest of the design assumes. Lower tiers still buy what they need for
                // themselves off a Broker — they simply do not speculate. Empty list disables
                // the whole mechanic without touching code.
                Codec.INT.optionalFieldOf("merchant_min_level", FALLBACK.merchantMinLevel)
                        .forGetter(Caravans::merchantMinLevel),
                // How much of its treasury a settlement will NOT put at risk. Merchant buying
                // stops once the bill would take the treasury below this share of itself, so a
                // town trades hard while it is rich and stops speculating when it is not. This
                // is the guard that keeps a run of resales that fall through — a buyer's
                // project completing while the caravan is still loading — from hollowing out
                // the treasury that pays for everything else the settlement does.
                Codec.DOUBLE.optionalFieldOf("merchant_reserve_fraction", FALLBACK.merchantReserveFraction)
                        .forGetter(Caravans::merchantReserveFraction),
                // How much better than cost the resale must look before the settlement buys.
                // A resale is NOT guaranteed, so a thin margin is a bad bet even when it is
                // technically positive; this also keeps barely-profitable churn from eating
                // caravan slots and moving prices at both ends for nothing.
                Codec.DOUBLE.optionalFieldOf("merchant_min_margin", FALLBACK.merchantMinMargin)
                        .forGetter(Caravans::merchantMinMargin),
                // How close a Create station has to be to a caravan-station hut for the two
                // to count as the same place, in blocks.
                //
                // THIS IS THE WHOLE INTERFACE BETWEEN rail and trade, so it is worth saying
                // what it is doing. A colony's frontage onto the trade network is its station
                // huts; a rail link means "a Create station stands at one of my frontages".
                // Rather than make a player bind the two with a command, the geometry says
                // it — and 24 blocks is about the span of a station building, so a platform
                // built around a hut qualifies and a mainline passing a hundred blocks away
                // does not.
                //
                // Zero disables rail links entirely and falls the whole system back on
                // distance, which is what every route ran on before this existed.
                Codec.INT.optionalFieldOf("rail_station_range", FALLBACK.railStationRange)
                        .forGetter(Caravans::railStationRange),
                Codec.INT.optionalFieldOf("small_order_wait_ticks", FALLBACK.smallOrderWaitTicks)
                        .forGetter(Caravans::smallOrderWaitTicks),
                Codec.DOUBLE.optionalFieldOf("route_hold_days", FALLBACK.routeHoldDays)
                        .forGetter(Caravans::routeHoldDays)
        ).apply(instance, Caravans::new));

        // Whether this tier may buy goods it does not need in order to resell them.
        public int maxLoadFor(String tier) {
            return maxLoad.getOrDefault(tier, 0);
        }

        // The load ceiling for a route of this length. Past `bulk_min_distance` the ordinary
        // per-tier cap is multiplied, so distant pairs trade in consignments rather than in
        // the same trickle a neighbouring pair uses.
        public int maxLoadFor(String tier, int distance) {
            int base = maxLoadFor(tier);
            if (bulkMinDistance <= 0 || distance < bulkMinDistance) {
                return base;
            }
            double scaled = base * Math.max(1.0D, bulkLoadMultiplier);
            return (int) Math.min(Integer.MAX_VALUE, Math.round(scaled));
        }

    }

    // Caravan staging: what it costs a settlement to run a shipment, and the window a
    // player has to claim and physically fulfil one instead (new — answers the previously
    // open "what do caravans cost to run" question, §6.6).
    //
    // A matched trade withdraws goods and payment immediately, exactly as it always has,
    // but does not become a travelling Caravan until the origin has gathered enough food
    // provisions - `ticksPerProvision` converts the shipment's own travel time into a food
    // requirement, so a longer haul costs more to run, same shape as travel time itself
    // scaling with distance.
    // What happens to a caravan BETWEEN dispatch and arrival: how likely it is to be lost,
    // what a pack animal is worth, and how often the presence layer looks for players.
    //
    // A separate section rather than four more components on Caravans, which already has
    // thirteen and whose every field is about CHOOSING a shipment - what to send, to whom,
    // how much. Nothing here affects that choice; it all applies once the choice is made.
    public record CaravanTravel(double lossChancePerThousandBlocks, double maxLossChance,
            double mountedLossFactor, double mountedSpeedFactor,
            int presenceIntervalTicks, int presenceRadius) {
        public static final CaravanTravel FALLBACK =
                new CaravanTravel(0.01D, 0.15D, 0.5D, 0.6D, 20, 128);

        public static final Codec<CaravanTravel> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                // Risk scales with the length of the haul, because that is the only thing
                // about a route the model knows. A flat per-journey chance would make a
                // 200-block hop between neighbours exactly as dangerous as a cross-continent
                // run, which would push play toward long hauls - the opposite of the
                // hub-and-spoke shape the rest of the economy is built to produce.
                Codec.DOUBLE.optionalFieldOf("loss_chance_per_thousand_blocks",
                                FALLBACK.lossChancePerThousandBlocks)
                        .forGetter(CaravanTravel::lossChancePerThousandBlocks),
                // The cap matters more than the rate. Township range is 1,000,000 blocks,
                // so an uncapped 1%-per-1000 would make every long-range shipment a certain
                // loss and silently delete the top tier's whole reason to exist.
                Codec.DOUBLE.optionalFieldOf("max_loss_chance", FALLBACK.maxLossChance)
                        .forGetter(CaravanTravel::maxLossChance),
                // A mounted caravan is harder to catch. Together with the speed factor below
                // this is what makes keeping a saddle on the shelf a real decision rather
                // than decoration: it buys both time and safety.
                Codec.DOUBLE.optionalFieldOf("mounted_loss_factor", FALLBACK.mountedLossFactor)
                        .forGetter(CaravanTravel::mountedLossFactor),
                // Travel time multiplier when mounted. 0.6 rather than something dramatic:
                // the point is that mounts are worth having, not that unmounted caravans are
                // unusable - a settlement with no tack must still be able to trade.
                Codec.DOUBLE.optionalFieldOf("mounted_speed_factor", FALLBACK.mountedSpeedFactor)
                        .forGetter(CaravanTravel::mountedSpeedFactor),
                // How often the presence pass runs. This is the one genuinely per-tick cost
                // the hybrid model adds, so it is a knob: on a loaded server it can be made
                // coarser without touching anything the economy depends on, because the
                // record - not the entity - is always the source of truth.
                Codec.INT.optionalFieldOf("presence_interval_ticks", FALLBACK.presenceIntervalTicks)
                        .forGetter(CaravanTravel::presenceIntervalTicks),
                // Pre-filter before the chunk-loaded test: no player within this many blocks
                // of the interpolated position means do not even ask the chunk source. Cheap
                // squared-distance maths against a handful of players, which is the common
                // case on a 20-slot server where most caravans are nowhere near anyone.
                Codec.INT.optionalFieldOf("presence_radius", FALLBACK.presenceRadius)
                        .forGetter(CaravanTravel::presenceRadius)
        ).apply(instance, CaravanTravel::new));
    }

    public record CaravanStaging(int ticksPerProvision, double courierRewardFraction,
            double stagingExpiryDays, double distanceRewardFraction, int distanceRewardCapBlocks) {
        // Placeholder magnitudes, same "Phase 2 tuning" spirit as CaravanService's own
        // BASE_TICKS/TICKS_PER_BLOCK constants - expect to retune against observed play.
        public static final CaravanStaging FALLBACK =
                new CaravanStaging(2000, 0.15D, 3.0D, 0.05D, 10000);

        public static final Codec<CaravanStaging> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.optionalFieldOf("ticks_per_provision", FALLBACK.ticksPerProvision)
                        .forGetter(CaravanStaging::ticksPerProvision),
                // The flat part of the freight charge, as a fraction of the goods payment (see
                // freight() below). The key still says "courier" because it once paid a player
                // who claimed the job; job claiming and courier packages were cut in 1.41.0,
                // and renaming a prices.json key is churn for no behaviour.
                Codec.DOUBLE.optionalFieldOf("courier_reward_fraction", FALLBACK.courierRewardFraction)
                        .forGetter(CaravanStaging::courierRewardFraction),
                // How long an UNCLAIMED job may sit in staging before it is refunded and
                // abandoned. Not a balance knob so much as a deadlock breaker: a staged job
                // has already withdrawn its cargo from the origin and its payment from the
                // buyer, so a job that can never provision holds real goods and real coin out
                // of the economy forever. Observed live: five jobs frozen 8.5-17.2 in-game
                // days, 410 items and 22,090 spurs, because the origin held no item carrying
                // a FOOD component and nothing else could ever clear the requirement.
                //
                // Generous on purpose. Normal provisioning takes `required` x 20 ticks (one
                // unit per staging check) - on the order of a game MINUTE - so anything near
                // this bound is a genuine deadlock rather than a slow shipment.
                Codec.DOUBLE.optionalFieldOf("staging_expiry_days", FALLBACK.stagingExpiryDays)
                        .forGetter(CaravanStaging::stagingExpiryDays),
                // The distance part of the freight charge: this fraction of the goods payment
                // PER 1000 BLOCKS of the haul. It is a cost of carriage, paid to whoever ran the
                // haul, and moves no colony's prices - so it does not break the standing rule
                // against distance price multipliers, which would undo hub concentration.
                Codec.DOUBLE.optionalFieldOf("distance_reward_fraction", FALLBACK.distanceRewardFraction)
                        .forGetter(CaravanStaging::distanceRewardFraction),
                // Stop scaling past this, so a cross-dimension notional distance cannot price
                // an absurd freight charge.
                Codec.INT.optionalFieldOf("distance_reward_cap_blocks", FALLBACK.distanceRewardCapBlocks)
                        .forGetter(CaravanStaging::distanceRewardCapBlocks)
        ).apply(instance, CaravanStaging::new));

        // The FREIGHT CHARGE for a shipment: what running this route costs, over and above the
        // goods themselves. One formula, one recipient rule, whoever hauls it:
        //
        //     freight = payment x (courier_reward_fraction + distance_reward_fraction x km)
        //
        // A flat base so a short hop is still worth someone's time, plus a per-1000-blocks
        // term so a long haul pays proportionally more — the same way travel time and
        // provisioning already scale with distance.
        //
        // This is charged to the BUYER at staging, exactly like the goods payment, and is
        // paid to the origin colony when its caravan completes the haul. A transfer, never a
        // mint: the route costs what it costs.
        public long freight(long payment, int distance) {
            if (payment <= 0L) {
                return 0L;
            }
            int effective = distanceRewardCapBlocks > 0 && distance > distanceRewardCapBlocks
                    ? distanceRewardCapBlocks : Math.max(0, distance);
            double rate = Math.max(0.0D, courierRewardFraction)
                    + Math.max(0.0D, distanceRewardFraction) * (effective / 1000.0D);
            return Math.round(payment * rate);
        }
    }

    // Spoilage: stock nobody has bought for days loses value (§6.3d).
    //
    // The clock is reset by OUTFLOW only — a player buying, or a caravan hauling out.
    // Selling more of something into a shelf that is already sitting untouched does not
    // refresh it, which is the whole point: a settlement is not a free warehouse, and
    // dumping goods into a market with no demand for them should be a losing move rather
    // than a neutral one.
    //
    // Applied identically to both sides of the spread, so it cannot open an arbitrage: it
    // scales bid and ask together and changes only with elapsed time, never as a result of
    // the trade being quoted. The one case where a trade DOES move it — a purchase resets
    // the clock, so buying stale stock makes it fresh again — is handled by the round-trip
    // backstop in PricingEngine, which prices the sell-back leg at the refreshed clock.
    // `purchaseRecovery` scales how far a purchase winds the clock back, as a multiple of
    // the share of the shelf that was bought. At 1.0, clearing a shelf entirely makes it
    // fully fresh again and taking a tenth of it recovers a tenth of the elapsed staleness.
    //
    // It is a knob rather than a constant because it trades two things off directly. Too
    // low and a player can park a stale pile as a permanent discount shelf, buying it down
    // only as fast as it decays. Too high and a big purchase revives the price so sharply
    // that the round-trip backstop has to hold the ask up to stay safe — which is exactly
    // the lopsided bid/ask that made stale goods un-buyable in the first place.
    public record Staleness(double graceDays, double halfLifeDays, double floorMultiplier,
            double purchaseRecovery) {
        public static final Staleness FALLBACK = new Staleness(4.0D, 3.0D, 0.10D, 0.5D);

        public static final Codec<Staleness> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.optionalFieldOf("grace_days", FALLBACK.graceDays).forGetter(Staleness::graceDays),
                Codec.DOUBLE.optionalFieldOf("half_life_days", FALLBACK.halfLifeDays).forGetter(Staleness::halfLifeDays),
                Codec.DOUBLE.optionalFieldOf("floor_multiplier", FALLBACK.floorMultiplier)
                        .forGetter(Staleness::floorMultiplier),
                Codec.DOUBLE.optionalFieldOf("purchase_recovery", FALLBACK.purchaseRecovery)
                        .forGetter(Staleness::purchaseRecovery)
        ).apply(instance, Staleness::new));

        // How far a purchase of `filled` out of `stock` winds the clock back, as a fraction
        // of the staleness accumulated so far.
        public double recoveryFor(int filled, int stock) {
            if (filled <= 0 || stock <= 0) {
                return 0.0D;
            }
            return Math.min(1.0D, Math.max(0.0D, purchaseRecovery) * filled / stock);
        }

        // 1.0 while inside the grace period, then halving every half-life, floored so a
        // good never becomes literally worthless. At the defaults that is full price for
        // four days, half by day seven, and down to the 10% floor around day sixteen.
        public double multiplierFor(long ticksSinceWanted) {
            double days = Math.max(0.0D, ticksSinceWanted) / 24000.0D;
            double overdue = days - Math.max(0.0D, graceDays);
            if (overdue <= 0.0D) {
                return 1.0D;
            }
            double half = Math.max(1.0e-3D, halfLifeDays);
            return Math.max(Math.max(0.0D, floorMultiplier), Math.pow(0.5D, overdue / half));
        }
    }

    // How goods absent from the curated table are handled (§6.3c).
    //
    // `enabled` false restores the old behaviour, where a settlement simply refuses
    // anything it has no explicit price for. Leaving it on is what makes a settlement an
    // asynchronous trade post between players rather than only a shop front for the
    // simulated economy.
    //
    // `craftDiscount` is not a flavour knob. Buying a good's ingredients from a settlement,
    // crafting, and selling the result back must not profit, and the worst case is an
    // output priced at the ceiling made from inputs sitting at the floor. That bounds the
    // discount at floor x (1 + spread/2) / (ceiling x (1 - spread/2)) = 0.80 x 1.15 /
    // (1.40 x 0.85) = 0.773; 0.70 keeps a margin. It doubles as the §3.1(d) statement that
    // raw materials are worth more to a village than the things made from them.
    public record Unlisted(boolean enabled, double craftDiscount, double fallbackBase, double maxBase) {
        public static final Unlisted FALLBACK = new Unlisted(true, 0.70D, 15.0D, 4000.0D);

        public static final Codec<Unlisted> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled).forGetter(Unlisted::enabled),
                Codec.DOUBLE.optionalFieldOf("craft_discount", FALLBACK.craftDiscount).forGetter(Unlisted::craftDiscount),
                Codec.DOUBLE.optionalFieldOf("fallback_base", FALLBACK.fallbackBase).forGetter(Unlisted::fallbackBase),
                Codec.DOUBLE.optionalFieldOf("max_base", FALLBACK.maxBase).forGetter(Unlisted::maxBase)
        ).apply(instance, Unlisted::new));
    }

    // Cost of chartering a village into a settlement (§6.1).
    //
    // Paid in EMERALDS, not coins, and that is load-bearing: Numismatics ships no recipe
    // for any coin, so the only way coins enter the world is a settlement paying a player
    // for goods. Chartering is therefore the act that creates the money supply, and it
    // cannot itself require money that does not exist yet.
    //
    // requiredLevel is a progression gate, xpCost is what is actually consumed — the two
    // are deliberately different, the same way an anvil gates on level without eating it.
    // startingFunds seeds the new settlement's treasury. It is not a courtesy: a settlement
    // buys with coins it holds, a new one holds none, and coins only enter the world when a
    // settlement pays a player — so a zero balance is a deadlock with no exit.
    // WHAT IT TAKES TO FOUND A NATION, and the reason there is a threshold at all.
    //
    // NATION-MODEL-SURVEY.md settled the founding story as "from a Minecolonies colony": the
    // pack cut vanilla villages, so there is nothing else to found one from, and the AFK
    // principle says resources come from colony effort — which makes the colony the unit of
    // effort and nationhood something you EARN by building one rather than buy.
    //
    // So the gate is growth, not money. Citizens are how many people chose to live there;
    // town hall level is how much was invested in the seat itself. Both, because either alone
    // is gameable: a colony can be levelled with no population, and a crowd can live in huts.
    //
    // `xp_cost` is a toll on top, matching what Charter already takes for a settlement, and
    // kept small — the threshold is the real price. `starting_treasury` seeds the nation so a
    // tithe has somewhere to land and an empire is not born unable to do anything.
    public record Nations(int minCitizens, int minTownHallLevel, int xpCost, long startingTreasury,
            long defenceCost, long researchCost, boolean requireConnection) {
        // Deliberately reachable rather than aspirational. A town hall at level 3 with eight
        // citizens is a real colony somebody has worked on for a few sessions, not an
        // end-game achievement — NATIONS.md plans for "ten city-states consolidating to two
        // or three empires", which needs ten foundings to be possible in the first place.
        public static final Nations FALLBACK =
                new Nations(8, 3, 100, 0L, 5000L, 20000L, true);

        public static final Codec<Nations> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.optionalFieldOf("min_citizens", FALLBACK.minCitizens)
                        .forGetter(Nations::minCitizens),
                Codec.INT.optionalFieldOf("min_town_hall_level", FALLBACK.minTownHallLevel)
                        .forGetter(Nations::minTownHallLevel),
                Codec.INT.optionalFieldOf("xp_cost", FALLBACK.xpCost).forGetter(Nations::xpCost),
                Codec.LONG.optionalFieldOf("starting_treasury", FALLBACK.startingTreasury)
                        .forGetter(Nations::startingTreasury),
                // THERE IS NO LEVY AND NO TITHE ANY MORE (2026-11-20). Both were a cut of a
                // settlement's PASSIVE INCOME, and passive income is gone — so there was
                // nothing left to skim, and re-basing them onto trade was rejected for the
                // reason the original comment gave: taxing trade would discourage the one
                // behaviour this whole pack is built to encourage.
                //
                // WHAT REPLACES THEM: money flows up as PAYMENT FOR SERVICES. A vassal leases
                // soldiers and research from its empire and pays for them, so the seat's
                // income is revenue rather than tribute. The user's framing: a small colony
                // sells what it makes to the empire's trade capital, accumulates a real stash,
                // and spends that stash on the things being in an empire gives it access to.
                // A benefit a vassal chose and paid for is legible; a gift arriving on a timer
                // is not.
                //
                // `starting_treasury` is 0 for the same reason settlements no longer get a
                // founding grant: the only faucet in the design is the reward for beating back
                // BLIGHT, paid to the empire that ran the campaign. Nothing else mints spurs.
                // That faucet is the SCULK, and it is built — see the `sculk` section.
                // WHAT A VASSAL PAYS its overlord for a mercenary squad in its own colony
                // (/nation lease defence). Inverted from how it shipped: the SEAT used to buy
                // this on a member's behalf, which cost the vassal nothing and gave a small
                // player nothing to spend money on.
                //
                // Minecolonies' own two-in-game-day cooldown per colony bounds it regardless,
                // so this is a cost rather than a rate limit. 0 makes defence free.
                Codec.LONG.optionalFieldOf("defence_cost", FALLBACK.defenceCost)
                        .forGetter(Nations::defenceCost),
                // WHAT A VASSAL PAYS for one research its empire already holds
                // (/nation lease research). Dearer than a mercenary squad on purpose: a squad
                // answers one raid and is gone, while a research is permanent and compounds.
                //
                // Pooled from the WHOLE empire rather than only from the overlord, lowest
                // depth first, so what a small colony gets first is the cheap early research
                // it actually wants. See EmpireService.offer.
                Codec.LONG.optionalFieldOf("research_cost", FALLBACK.researchCost)
                        .forGetter(Nations::researchCost),
                // MUST TWO NATIONS BE JOINED BY A ROAD BEFORE ONE CAN VASSALISE THE OTHER?
                //
                // On by default, because it is the best thing about the mechanic. A
                // Minecolonies colony CONNECTION is a signposted, pathfinding-verified road
                // between two gatehouses that Minecolonies tears down again if the road is
                // destroyed. Requiring one means an empire has to be physically built, its
                // extent is legible on the ground, and cutting a road is a real act — and
                // NATION-MODEL-SURVEY.md already argued for exactly this shape when it
                // proposed that "player-built infrastructure declare the link… which is also
                // better game design, because it makes the connection something you BUILD".
                //
                // Off makes vassalage reachable by command alone, which is what a server
                // without Minecolonies, or one that would rather not make diplomacy a
                // building project, will want.
                Codec.BOOL.optionalFieldOf("require_connection", FALLBACK.requireConnection)
                        .forGetter(Nations::requireConnection)
        ).apply(instance, Nations::new));
    }

    public record Charter(int requiredLevel, int xpCost, int emeraldCost, int villageSearchRadius,
            StartingStock startingStock) {
        public static final Charter FALLBACK =
                new Charter(30, 100, 64, 32, StartingStock.FALLBACK);

        public static final Codec<Charter> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.optionalFieldOf("required_level", FALLBACK.requiredLevel).forGetter(Charter::requiredLevel),
                Codec.INT.optionalFieldOf("xp_cost", FALLBACK.xpCost).forGetter(Charter::xpCost),
                Codec.INT.optionalFieldOf("emerald_cost", FALLBACK.emeraldCost).forGetter(Charter::emeraldCost),
                Codec.INT.optionalFieldOf("village_search_radius", FALLBACK.villageSearchRadius)
                        .forGetter(Charter::villageSearchRadius),
                StartingStock.CODEC.optionalFieldOf("starting_stock", StartingStock.FALLBACK)
                        .forGetter(Charter::startingStock)
        ).apply(instance, Charter::new));
    }

    // Goods a village already has on the shelf the day it is chartered (§6.1).
    //
    // A settlement founded with an empty warehouse is not a marketplace, it is a
    // suggestion box: every row shows zero stock, every Buy button is dead, and the only
    // thing a player can do is sell into it. Seeding stock makes it a place you can
    // actually trade at from the first minute.
    //
    // Randomised on TWO axes, deliberately (widened 2026-07-29): how many distinct goods a
    // village carries at all, and how much of each. A settlement that stocked a little of
    // everything had no character — every market looked identical, the §6.3b "show only
    // what is actionable" filter had nothing to filter, and §6.6 caravans had no reason to
    // exist because nowhere was ever short of anything.
    //
    // `minGoodsFraction`/`maxGoodsFraction` pick how much of the priced table a village
    // deals in at founding. At 0.15..0.85 of a 33-entry table that is anywhere from 5 to 28
    // goods, so one village is a specialist and the next is a proper trading post.
    //
    // Quantities are derived from VALUE, not picked per item: `valuePerItem` spurs' worth
    // at base price, so a founding stock is a comparable amount of wealth in each good
    // rather than a flat count that would mean 30 diamonds and 30 cobblestone.
    // `valueSpread` then scales that LOG-uniformly, which is what makes the range genuinely
    // wide without ever going negative: at 1.3 the multiplier runs e^-1.3 to e^+1.3, a
    // factor of 0.27x to 3.7x, and the distribution is symmetric in ratio rather than in
    // absolute spurs. A plain +/- fraction cannot do that — it clips at zero on one side
    // and barely moves on the other.
    //
    // Both caps protect the settlement's ability to keep trading. `maxPerItem` stops a good
    // with a base price under a spur from arriving by the thousand, and `capacityFraction`
    // bounds the whole seed as a share of tier capacity so a new settlement still has room
    // to buy what players bring it.
    // What a village already has on the shelf the day it is chartered.
    //
    // Two fields here exist because of a live defect, found in play 2026-08-23: settlements
    // were opening with **late-game Create blocks in stock** — one had a Create Addition
    // alternator. Nothing about the seeding code changed; the PRICE TABLE it draws from grew
    // from 93 mundane raw materials to 317 entries covering netherite, precision mechanisms,
    // nether stars and the whole Create ladder, and this walked straight over all of it.
    //
    //   - `maxItemValue` caps what a founding assortment may contain at all. A village stall
    //     holds sand, wool, planks and a few tools; it does not hold an alternator at any
    //     price, and no amount of tuning the AMOUNT makes one plausible.
    //   - `minGoods`/`maxGoods` count goods absolutely, replacing the fraction-of-the-table
    //     pair that shipped before. That is the more important fix, because the fractions
    //     were the mechanism by which this got worse silently: 0.15-0.85 was written against
    //     a 33-item table and read as "5 to 28 goods", and the same numbers against 317
    //     items mean 48 to 269. Anything expressed as a fraction of a table someone else
    //     maintains will drift the moment that table grows. The fractions are still read as
    //     a fallback for a datapack that sets no counts.
    public record StartingStock(double valuePerItem, double valueSpread, double minGoodsFraction,
            double maxGoodsFraction, int minGoods, int maxGoods, double maxItemValue,
            int maxPerItem, double capacityFraction) {
        public static final StartingStock FALLBACK =
                new StartingStock(450.0D, 1.3D, 0.15D, 0.85D, 8, 24, 200.0D, 128, 0.5D);

        public static final Codec<StartingStock> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.optionalFieldOf("value_per_item", FALLBACK.valuePerItem)
                        .forGetter(StartingStock::valuePerItem),
                Codec.DOUBLE.optionalFieldOf("value_spread", FALLBACK.valueSpread)
                        .forGetter(StartingStock::valueSpread),
                Codec.DOUBLE.optionalFieldOf("min_goods_fraction", FALLBACK.minGoodsFraction)
                        .forGetter(StartingStock::minGoodsFraction),
                Codec.DOUBLE.optionalFieldOf("max_goods_fraction", FALLBACK.maxGoodsFraction)
                        .forGetter(StartingStock::maxGoodsFraction),
                Codec.INT.optionalFieldOf("min_goods", FALLBACK.minGoods).forGetter(StartingStock::minGoods),
                Codec.INT.optionalFieldOf("max_goods", FALLBACK.maxGoods).forGetter(StartingStock::maxGoods),
                Codec.DOUBLE.optionalFieldOf("max_item_value", FALLBACK.maxItemValue)
                        .forGetter(StartingStock::maxItemValue),
                Codec.INT.optionalFieldOf("max_per_item", FALLBACK.maxPerItem).forGetter(StartingStock::maxPerItem),
                Codec.DOUBLE.optionalFieldOf("capacity_fraction", FALLBACK.capacityFraction)
                        .forGetter(StartingStock::capacityFraction)
        ).apply(instance, StartingStock::new));

        // How many distinct goods this assortment carries, given how many are eligible.
        // Absolute counts win when set; the old fractions are the fallback.
        public int goodsCount(int eligible, net.minecraft.util.RandomSource random) {
            if (eligible <= 0) {
                return 0;
            }
            int low = Math.min(minGoods, maxGoods);
            int high = Math.max(minGoods, maxGoods);
            if (high <= 0) {
                double lowF = Mth.clamp(Math.min(minGoodsFraction, maxGoodsFraction), 0.0D, 1.0D);
                double highF = Mth.clamp(Math.max(minGoodsFraction, maxGoodsFraction), 0.0D, 1.0D);
                double fraction = lowF + random.nextDouble() * (highF - lowF);
                return Mth.clamp((int) Math.round(eligible * fraction), 1, eligible);
            }
            int rolled = low + (high > low ? random.nextInt(high - low + 1) : 0);
            return Mth.clamp(rolled, 1, eligible);
        }
    }

    // Merges another config over this one: item entries override by key, and a later
    // file's defaults win outright. Lets other datapacks extend the price table.
    public MarketConfig mergedWith(MarketConfig other) {
        Map<Item, ItemPrice> mergedItems = new HashMap<>(this.items);
        mergedItems.putAll(other.items);
        return new MarketConfig(other.defaults, other.treasury, other.charter, other.unlisted,
                other.staleness, other.caravans, other.caravanStaging, other.caravanTravel, other.foodNeeds,
                other.tiers, other.nations, other.sculk, other.sculkTerrain,
                other.sculkPressure, other.sculkStamina, other.sculkBloom,
                other.invasions, other.freight, other.economy, other.generators, other.claims, other.gazette,
                other.toasts, other.envoys, other.festivals, mergedItems);
    }

    // Settlement coin economy (§6.3). Settlements earn from player purchases, caravan
    // sales, and a slow passive accrual scaled by how actively traded and how populated they
    // are. (Completed projects used to be the third source; the project system is gone.)
    //
    // The passive accrual is money from thin air, which makes it a faucet — so it is
    // bounded twice, per Principle 2: the rate scales with activity and population (both of
    // which need players), and a tier-scaled cap stops it accruing forever while a
    // settlement sits idle. Earned income may exceed the cap; only passive accrual stops.
    //
    // "Health" (how reliably a project's scheduled draws were met) used to be a THIRD
    // factor here — removed in the second patch (2026-07-29), on the user's explicit
    // instruction to scrap it alongside "days of supply" rather than keep tuning it. It had
    // already been redesigned once (§6.4a/§6.4b in the design doc's history) to stop
    // collapsing on project completion and to stop multiplying income to exactly zero, and
    // was still reported as too punishing. Activity and population are what remain, per the
    // user's own instruction to keep them.
    // KEYED BY TOWN HALL LEVEL, "0".."5", since 2026-11-20. It used to be keyed by a
    // `thee` settlement tier bought with coins; a town hall level is Minecolonies' own ladder,
    // raised by hauling real materials to a real Builder. So passive income is now keyed to
    // something the colony earned rather than to something a rich player could buy — the AFK
    // principle, applied to the one number it was never applied to.
    //
    // The values are the old five tiers' values moved across one for one, so the tuning that
    // several passes went into is preserved: level 1 is what an outpost paid, level 5 what a
    // township paid. Level 0 (no town hall, or no colony bound) pays nothing, because a
    // holding with no town hall is not a going concern.
    public record Treasury(
            double activityReferenceVolume,
            double minActivityFactor,
            double maxActivityFactor,
            long activityHalfLifeTicks,
            double housingBonusPerBed,
            int housingCap) {

        // ALL THAT IS LEFT HERE FEEDS PRICING, NOT INCOME. `passive_income_per_day` and
        // `passive_cap` are gone with the faucet; the activity curve and the housing bonus
        // stay because PricingEngine's settlement nudge reads both. The name of this record is
        // now slightly wrong and is kept rather than churned through every call site.
        public static final Treasury FALLBACK = new Treasury(
                20000.0D, 0.15D, 2.0D, 48000L, 0.04D, 20);

        private static final Codec<Map<String, Double>> TIERED = Codec.unboundedMap(Codec.STRING, Codec.DOUBLE);

        public static final Codec<Treasury> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.optionalFieldOf("activity_reference_volume", FALLBACK.activityReferenceVolume).forGetter(Treasury::activityReferenceVolume),
                Codec.DOUBLE.optionalFieldOf("min_activity_factor", FALLBACK.minActivityFactor).forGetter(Treasury::minActivityFactor),
                Codec.DOUBLE.optionalFieldOf("max_activity_factor", FALLBACK.maxActivityFactor).forGetter(Treasury::maxActivityFactor),
                Codec.LONG.optionalFieldOf("activity_half_life_ticks", FALLBACK.activityHalfLifeTicks).forGetter(Treasury::activityHalfLifeTicks),
                // Passive income also scales with housing capacity — a live bed count via
                // Housing.capacity (reworked from an earlier villager-headcount snapshot on
                // the user's explicit instruction: headcount reflected who happened to be
                // standing there, not a settlement's actual capacity to safely house people).
                // Same defaults as production's own bonus, deliberately: one number for a
                // player to reason about, not two.
                Codec.DOUBLE.optionalFieldOf("housing_bonus_per_bed", FALLBACK.housingBonusPerBed)
                        .forGetter(Treasury::housingBonusPerBed),
                Codec.INT.optionalFieldOf("housing_cap", FALLBACK.housingCap).forGetter(Treasury::housingCap)
        ).apply(instance, Treasury::new));


        // 1.0 at zero beds, rising by housingBonusPerBed per bed up to housingCap beds.
        public double housingFactor(int beds) {
            int counted = Math.max(0, Math.min(beds, Math.max(0, housingCap)));
            return 1.0D + Math.max(0.0D, housingBonusPerBed) * counted;
        }


    }


    // THE BLIGHT (SCULK.md). The pack's antagonist, and since `thee 1.24.0` removed every spur
    // faucet, the ONLY thing that mints money: spurs are the reward for beating it back, paid
    // to the empire that ran the campaign.
    //
    // All of it is arithmetic over a short list of nodes. Nothing here is per-chunk or
    // per-block, which is the whole performance argument of SCULK.md on a 3-4 GB server with
    // no world border.
    // How the sculk reaches the surface: where it plants catalysts, and how hard a kill
    // near one pushes the border out.
    //
    // The first version of this section converted whole chunks to sculk and started cities
    // at stage 2. Both are gone - see SculkTerrain for why - and `starting_stage` now
    // defaults to 0, which is what SCULK.md always said a found city should be.
    public record SculkTerrain(int startingStage, int chunksPerCatalyst, int catalystsPerTick,
            int sweepIntervalTicks, int sweepRadiusChunks, int depositOneIn, int anchorWindowTicks, int shieldDownTicks) {
        public static final SculkTerrain FALLBACK = new SculkTerrain(0, 6, 2, 1200, 8, 32, 40, 6000);

        public static final Codec<SculkTerrain> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                // The stage a newly discovered Ancient City starts at. **0, meaning vanilla.**
                //
                // Briefly 2 on 2026-11-21, which made walking into a city blacken several
                // chunks within minutes and broke the `sculk-discovery` scenario, whose
                // whole point is that discovery changes nothing. Left configurable because
                // the knob is useful for testing, but off by default.
                Codec.INT.optionalFieldOf("starting_stage", FALLBACK.startingStage)
                        .forGetter(SculkTerrain::startingStage),
                // One catalyst candidate per this many chunks, chosen deterministically from
                // the chunk coordinate. Sparse on purpose: catalysts are seeds, and the
                // visible sculk is what grows FROM them, not what is planted.
                Codec.INT.optionalFieldOf("chunks_per_catalyst", FALLBACK.chunksPerCatalyst)
                        .forGetter(SculkTerrain::chunksPerCatalyst),
                // Per-tick planting budget. Small, because planting is rare and each one is
                // a single block write; this exists to bound a player flying into a large
                // node, not because the normal case is expensive.

                Codec.INT.optionalFieldOf("catalysts_per_tick", FALLBACK.catalystsPerTick)
                        .forGetter(SculkTerrain::catalystsPerTick),
                // How often the sweep below runs. Chunk-load events alone are not
                // enough: a node that GROWS while you are standing in already-loaded
                // chunks would never seed them, because they are not going to load
                // again. Once a minute is far more often than a node changes size.
                Codec.INT.optionalFieldOf("sweep_interval_ticks", FALLBACK.sweepIntervalTicks)
                        .forGetter(SculkTerrain::sweepIntervalTicks),
                // The sweep looks at chunks around PLAYERS, not around nodes, and this
                // is its radius in chunks.
                //
                // Scanning a node's whole reach would be O(nodes x radius^2) - a
                // stage-2 node is 625 chunks, so fifty of them is a 31,000-chunk spike
                // every sweep, most of it nowhere near anybody. Around players it is
                // O(players x radius^2) with a small radius, and it covers exactly the
                // chunks where a catalyst could be seen being planted.
                Codec.INT.optionalFieldOf("sweep_radius_chunks", FALLBACK.sweepRadiusChunks)
                        .forGetter(SculkTerrain::sweepRadiusChunks),
                // When a dead city's sculk goes back, about one sculk block in this many is put
                // back as a Sculk Deposit instead (#118, sculk/SculkDeposits). 0 leaves none.
                Codec.INT.optionalFieldOf("deposit_one_in", FALLBACK.depositOneIn)
                        .forGetter(SculkTerrain::depositOneIn),
                // THE HEART'S ANCHORS (sculk/SculkAnchors). Every Anchor must fall within this
                // many ticks of the first for the shield to drop: two seconds. The user's words:
                // "a good second or so of window maybe more".
                Codec.INT.optionalFieldOf("anchor_window_ticks", FALLBACK.anchorWindowTicks)
                        .forGetter(SculkTerrain::anchorWindowTicks),
                // And how long it then stays down before the Anchors regrow: five minutes.
                Codec.INT.optionalFieldOf("shield_down_ticks", FALLBACK.shieldDownTicks)
                        .forGetter(SculkTerrain::shieldDownTicks)
        // NO SEPARATE KILL->GROWTH KNOB HERE, deliberately. SculkService.onDeath already
        // feeds a node when something dies inside its reach, scaled by what died (mob,
        // then colony citizen, then player) through sculk.mass_per_*_death. Adding a
        // second channel for "died near a catalyst" would mean two settings that both
        // look like the growth rate and disagree. Tune the existing ones.
        ).apply(instance, SculkTerrain::new));
    }

    // How much an empire provokes the sculk near it. See sculk/SculkPressure for the
    // formula and the reasoning; these are the knobs.
    public record SculkPressure(int radiusBlocks, double perEmpireMember,
            double maxGrowthMultiplier, int safeRadiusBlocks) {
        public static final SculkPressure FALLBACK = new SculkPressure(256, 0.25D, 6.0D, 48);

        public static final Codec<SculkPressure> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                // How close an empire has to be before the sculk reacts at all. Outside
                // this, a node sits at its baseline forever.
                Codec.INT.optionalFieldOf("radius_blocks", FALLBACK.radiusBlocks)
                        .forGetter(SculkPressure::radiusBlocks),
                // Extra pressure per settlement in the nearest one's empire, beyond the
                // first. A lone colony provokes least; a sprawling empire most.
                Codec.DOUBLE.optionalFieldOf("per_empire_member", FALLBACK.perEmpireMember)
                        .forGetter(SculkPressure::perEmpireMember),
                // Growth multiplier at FULL pressure. The baseline is deliberately almost
                // nothing, so this is what makes a contested node actually move.
                Codec.DOUBLE.optionalFieldOf("max_growth_multiplier", FALLBACK.maxGrowthMultiplier)
                        .forGetter(SculkPressure::maxGrowthMultiplier),
                // THE SAFEGUARD. No catalyst is ever planted within this many blocks of a
                // settlement centre, however much pressure there is and whatever an
                // invasion is doing. A nation can be pushed back to its walls and never
                // through them, so no invasion can take a colony to a place it cannot
                // recover from.
                Codec.INT.optionalFieldOf("safe_radius_blocks", FALLBACK.safeRadiusBlocks)
                        .forGetter(SculkPressure::safeRadiusBlocks)
        ).apply(instance, SculkPressure::new));
    }

    // What an Ancient City can SPEND, and what it costs to act.
    //
    // Each city is its own hive mind with a pool of points. It earns them every growth
    // cycle, scaled by band and by pressure, and spends them to push its border out and to
    // put mobs in the field. A quiet city earns almost nothing and therefore does almost
    // nothing; a contested one is rich and dangerous. That is the whole design: the threat
    // is something players create by crowding or fighting it.
    public record SculkStamina(long incomePerCycle, long cap, long massPerPoint,
            long growthSpendPerCycle, long invasionCost, long perBlockDestroyed) {
        public static final SculkStamina FALLBACK =
                new SculkStamina(4L, 3_000L, 1L, 100L, 1_200L, 15L);

        public static final Codec<SculkStamina> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                // Base income per growth cycle, before band and pressure. Small on purpose:
                // at the core band (x0.5) and no pressure that is 2 points every five
                // minutes, which is the "barely a thing" baseline.
                Codec.LONG.optionalFieldOf("income_per_cycle", FALLBACK.incomePerCycle)
                        .forGetter(SculkStamina::incomePerCycle),
                // Ceiling on the pool. Without one a city could bank weeks of quiet and
                // then spend it in a single afternoon, which reads as a bug rather than as
                // a threat that built up.
                Codec.LONG.optionalFieldOf("cap", FALLBACK.cap).forGetter(SculkStamina::cap),
                // Mass bought per point spent - the exchange rate between "can act" and
                // "holds ground".
                Codec.LONG.optionalFieldOf("mass_per_point", FALLBACK.massPerPoint)
                        .forGetter(SculkStamina::massPerPoint),
                // Most it will convert to territory in one cycle, so a rich city expands
                // fast but never instantly.
                Codec.LONG.optionalFieldOf("growth_spend_per_cycle", FALLBACK.growthSpendPerCycle)
                        .forGetter(SculkStamina::growthSpendPerCycle),
                // What an invasion costs. Deliberately steep: at full pressure on the
                // frontier a city earns about 48 a cycle, so this is roughly 25 cycles of
                // being actively contested. A quiet city can never afford one, which is the
                // point - invasions should only happen at a hotspot players are fighting.
                Codec.LONG.optionalFieldOf("invasion_cost", FALLBACK.invasionCost)
                        .forGetter(SculkStamina::invasionCost),
                // Points earned per sculk block a player destroys inside the city's reach.
                // Cutting the sculk back IS the other pressure source: it makes that city
                // richer and more dangerous, so clearing ground is a commitment rather than
                // a chore you can half-finish.
                Codec.LONG.optionalFieldOf("per_block_destroyed", FALLBACK.perBlockDestroyed)
                        .forGetter(SculkStamina::perBlockDestroyed)
        ).apply(instance, SculkStamina::new));
    }

    // HOW THE GROUND ACTUALLY TURNS, at a scale a player can see.
    //
    // Catalysts alone cannot do this and no amount of them will. A catalyst converts within
    // about eight blocks of a death with charge decaying over distance, so a map square
    // 4-48 chunks across was being represented on the ground by a few dinner-plate patches.
    // Planting more of them is not the answer either: a catalyst is a block entity with a
    // game-event listener, so thousands of them is a real tick cost for a still-wrong look.
    //
    // So the bloom drives vanilla's WORLDGEN spreader directly - the one that builds the
    // sculk floor of a deep dark - with a charge budget scaled by stage. Same code, same
    // organic shapes, same block choices as vanilla; only the budget differs. Crucially it
    // converts only `BlockTags.SCULK_REPLACEABLE_WORLD_GEN`: natural ground, never
    // cobblestone, planks, glass or anything else somebody placed.
    //
    // This is NOT the whole-chunk conversion that was removed on 2026-11-21. That one
    // rewrote the top block of all 256 columns of every held chunk on load, instantly and
    // everywhere. This grows outward from seed points over many passes, only in loaded
    // chunks near a player, bounded per pass, and still never inside a settlement.
    public record SculkBloom(int intervalTicks, int radiusChunks, int chunksPerBloom,
            int seedsPerPass, int iterationsPerSeed, Map<String, Integer> chargePerStage) {
        public static final SculkBloom FALLBACK = new SculkBloom(200, 6, 3, 2, 16,
                Map.of("1", 150, "2", 350, "3", 650, "4", 1_000));

        public static final Codec<SculkBloom> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                // Every ten seconds. Often enough that ground visibly turns while somebody
                // stands and watches, rare enough that it is nowhere near the hot path.
                // 0 disables the bloom entirely and leaves catalysts as the only spread.
                Codec.INT.optionalFieldOf("interval_ticks", FALLBACK.intervalTicks)
                        .forGetter(SculkBloom::intervalTicks),
                // How far around a PLAYER to look for ground to turn. Around players rather
                // than around nodes, for the same reason the catalyst sweep is: a stage-2
                // node covers 625 chunks and ground nobody can see does not need to have
                // turned yet.
                Codec.INT.optionalFieldOf("radius_chunks", FALLBACK.radiusChunks)
                        .forGetter(SculkBloom::radiusChunks),
                // One bloom site per this many chunks, chosen deterministically from the
                // chunk coordinate - so the same chunk is always a site or always is not,
                // and the result does not depend on who walked where first.
                Codec.INT.optionalFieldOf("chunks_per_bloom", FALLBACK.chunksPerBloom)
                        .forGetter(SculkBloom::chunksPerBloom),
                // THE COST CEILING. At most this many seeds are grown per pass, however many
                // players and nodes there are. Everything else about this feature is bounded
                // by this one number.
                Codec.INT.optionalFieldOf("seeds_per_pass", FALLBACK.seedsPerPass)
                        .forGetter(SculkBloom::seedsPerPass),
                // How many times each seed's cursors are stepped. Vanilla's own sculk patch
                // feature runs its spreader in exactly this shape; more steps means the
                // patch finishes growing in one pass rather than looking half-drawn.
                Codec.INT.optionalFieldOf("iterations_per_seed", FALLBACK.iterationsPerSeed)
                        .forGetter(SculkBloom::iterationsPerSeed),
                // CHARGE BY STAGE - this is the dial that makes stage mean something on the
                // ground. Vanilla's MAX_CHARGE is 1,000, which is a deep-dark-sized field, so
                // stage 4 gets exactly that and stage 1 gets a scattering.
                Codec.unboundedMap(Codec.STRING, Codec.INT)
                        .optionalFieldOf("charge_per_stage", FALLBACK.chargePerStage)
                        .forGetter(SculkBloom::chargePerStage)
        ).apply(instance, SculkBloom::new));

        public int chargeFor(int stage) {
            return chargePerStage.getOrDefault(Integer.toString(stage), 0);
        }
    }

    public record Sculk(int cycleTicks, Map<String, Long> stageMass,
            Map<String, Integer> stageRadiusChunks, int seedReachChunks,
            long massPerMobDeath, long massPerCitizenDeath, long massPerPlayerDeath,
            long massPerStrike, double bountyPerMass, Map<String, Long> killBounty,
            int coreRadiusBlocks, int frontierRadiusBlocks,
            Map<String, Double> bandGrowth, Map<String, Integer> bandStageCeiling,
            boolean enabled, boolean bounty) {

        public static final Sculk FALLBACK = new Sculk(
                // Every five in-game minutes. Growth is described in per-cycle terms and a
                // coarse interval keeps this off the hot path entirely.
                6000,
                // MASS THRESHOLDS for stages 1-4. Geometric, so each stage takes roughly three
                // times the feeding of the one below and a stage-4 node is months of neglect
                // rather than an accident.
                Map.of("1", 500L, "2", 2_000L, "3", 8_000L, "4", 30_000L),
                // REACH IN CHUNKS per stage. Stage 1 is "veins near the city"; stage 4 is "a
                // regional power... reaches multiple provinces" - 48 chunks is 768 blocks,
                // which genuinely overlaps a province without swallowing the map.
                Map.of("1", 4, "2", 12, "3", 24, "4", 48),
                // HOW FAR A CITY THAT HAS NOT WOKEN YET CAN STILL BE FED, in chunks.
                //
                // THIS EXISTS BECAUSE STAGE 0 WAS A TRAP. A newly generated Ancient City
                // starts at mass 0, and `stageAt` returns 0 for a stage-0 node on every
                // chunk including its own - so `strongestAt` matched nothing, and a death
                // anywhere near a fresh city fed nothing at all. Catalyst planting is
                // gated the same way, so no sculk appeared either. The only channel that
                // still worked was the passive trickle, which meant a brand-new city was
                // inert for hours no matter what a player did to it. Reported from play
                // 2026-11-22: "I killed a bunch of goats and nothing happens."
                //
                // 2 chunks, so standing at the city and fighting wakes it, and a kill a
                // long way off still does not. Feeding only - this reach draws nothing on
                // the map, blocks no claims and plants no catalysts, because a city
                // nobody has woken should still look like scenery.
                2,
                // DEATHS ARE THE MAIN CHANNEL. A citizen is worth 20 mobs and a player 100, so
                // a node on a colony's doorstep feeds on the colony, and fighting inside a
                // field is a real cost rather than free XP.
                5L, 100L, 500L,
                // What one strike on a Heart takes off. 250 means a stage-2 node (2,000 mass)
                // falls to about eight strikes and a stage-4 node needs 120 - a siege.
                250L,
                // SPURS PER MASS REMOVED, paid as the fight happens. 2.0 makes chipping a
                // stage-4 node down worth 60,000 spurs on its own, so a failed raid still
                // earned something and the shrinking ring is visibly worth money.
                2.0D,
                // THE LUMP ON A KILL, split by contribution and priced on the stage the node
                // HAD. A stage-4 kill is the server-wide achievement; it should fund an empire
                // for a long while.
                Map.of("1", 20_000L, "2", 80_000L, "3", 250_000L, "4", 900_000L),
                // THE CONCENTRIC WORLD. Inside 3,000 blocks of origin is the core; past 15,000
                // is the frontier. The same mechanic that makes the frontier lucrative makes it
                // dangerous, with no second system required.
                3_000, 15_000,
                Map.of("core", 0.5D, "middle", 1.0D, "frontier", 2.0D),
                // STAGE CEILINGS BY BAND: a core node is a starter threat that can never become
                // a regional power, and only the frontier reaches stage 4.
                Map.of("core", 2, "middle", 3, "frontier", 4),
                // SHELVED (#80): off until the Sculk gets its own update. See sculk/SculkSwitch
                // for what stands down. Nodes, mass and Hearts stay saved as they are.
                false,
                // THE BOUNTY IS OFF (thee 1.69.0, #118). Beating the Sculk back paid spurs because
                // it was the pack's only faucet; the need-backed mint does that job now, and the
                // Sculk's reward is to be a material. With `bounty` false a strike and a kill pay
                // nothing, whatever bounty_per_mass and kill_bounty say - a kill alone was worth
                // up to 900,000 spurs, and that must not come back by accident the day `enabled`
                // does. Who struck how hard is still recorded: the material will be shared on it.
                false);

        private static final Codec<Map<String, Long>> MASSES =
                Codec.unboundedMap(Codec.STRING, Codec.LONG);
        private static final Codec<Map<String, Integer>> COUNTS =
                Codec.unboundedMap(Codec.STRING, Codec.INT);

        public static final Codec<Sculk> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.optionalFieldOf("cycle_ticks", FALLBACK.cycleTicks)
                        .forGetter(Sculk::cycleTicks),
                MASSES.optionalFieldOf("stage_mass", FALLBACK.stageMass)
                        .forGetter(Sculk::stageMass),
                COUNTS.optionalFieldOf("stage_radius_chunks", FALLBACK.stageRadiusChunks)
                        .forGetter(Sculk::stageRadiusChunks),
                Codec.INT.optionalFieldOf("seed_reach_chunks", FALLBACK.seedReachChunks)
                        .forGetter(Sculk::seedReachChunks),
                Codec.LONG.optionalFieldOf("mass_per_mob_death", FALLBACK.massPerMobDeath)
                        .forGetter(Sculk::massPerMobDeath),
                Codec.LONG.optionalFieldOf("mass_per_citizen_death", FALLBACK.massPerCitizenDeath)
                        .forGetter(Sculk::massPerCitizenDeath),
                Codec.LONG.optionalFieldOf("mass_per_player_death", FALLBACK.massPerPlayerDeath)
                        .forGetter(Sculk::massPerPlayerDeath),
                Codec.LONG.optionalFieldOf("mass_per_strike", FALLBACK.massPerStrike)
                        .forGetter(Sculk::massPerStrike),
                Codec.DOUBLE.optionalFieldOf("bounty_per_mass", FALLBACK.bountyPerMass)
                        .forGetter(Sculk::bountyPerMass),
                MASSES.optionalFieldOf("kill_bounty", FALLBACK.killBounty)
                        .forGetter(Sculk::killBounty),
                Codec.INT.optionalFieldOf("core_radius_blocks", FALLBACK.coreRadiusBlocks)
                        .forGetter(Sculk::coreRadiusBlocks),
                Codec.INT.optionalFieldOf("frontier_radius_blocks", FALLBACK.frontierRadiusBlocks)
                        .forGetter(Sculk::frontierRadiusBlocks),
                Codec.unboundedMap(Codec.STRING, Codec.DOUBLE)
                        .optionalFieldOf("band_growth", FALLBACK.bandGrowth)
                        .forGetter(Sculk::bandGrowth),
                COUNTS.optionalFieldOf("band_stage_ceiling", FALLBACK.bandStageCeiling)
                        .forGetter(Sculk::bandStageCeiling),
                Codec.BOOL.optionalFieldOf("enabled", FALLBACK.enabled)
                        .forGetter(Sculk::enabled),
                Codec.BOOL.optionalFieldOf("bounty", FALLBACK.bounty)
                        .forGetter(Sculk::bounty)
        ).apply(instance, Sculk::new));

        // Mass needed for a stage. Long.MAX_VALUE for an unconfigured stage, so a missing
        // entry means "unreachable" rather than "free".
        public long massFor(int stage) {
            return stageMass.getOrDefault(Integer.toString(stage), Long.MAX_VALUE);
        }

        public int radiusFor(int stage) {
            return stageRadiusChunks.getOrDefault(Integer.toString(stage), 0);
        }

        public long killBountyFor(int stage) {
            return killBounty.getOrDefault(Integer.toString(stage), 0L);
        }

        public double growthFor(String band) {
            return bandGrowth.getOrDefault(band, 1.0D);
        }

        public int ceilingFor(String band) {
            return bandStageCeiling.getOrDefault(band, 4);
        }
    }


    // SCULK INVASIONS: what an EMPIRE's border gets instead of an ordinary Minecolonies raid.
    //
    // The user's framing: *"Minecolonies default raids are perfect for an individual colony, but
    // if an empire's border is up against sculk, then that border becomes subject to a sculk
    // invasion which can be much harder than Minecolonies raids since it's our big bad global
    // front PvE enemy."*
    //
    // So neither system replaces the other. Minecolonies keeps raiding every colony on its own
    // schedule, untouched. This is an extra, heavier thing that only reaches EMPIRE MEMBERS
    // whose border touches a live node — the first real cost of vassalage, and the reason
    // `/nation lease defence` exists.
    //
    // Its own record rather than more fields on `Sculk`: that one is already at fifteen
    // components and RecordCodecBuilder stops at sixteen.
    public record Invasions(int cycleTicks, int minStage, int cooldownTicks,
            Map<String, Integer> packByStage, Map<String, List<String>> rosterByStage,
            int wardenFromStage, int spawnRadiusBlocks, boolean requirePlayerNearby,
            long massBurst) {

        public static final Invasions FALLBACK = new Invasions(
                // Once per in-game day, so a colony on a bad border is under real pressure
                // without the server being a siege simulator.
                24000,
                // Stage 2 and up. Stage 1 is "veins near the city" and should not be sending
                // armies anywhere.
                2,
                // Three in-game days between invasions of the SAME colony, so an empire can
                // lose a fight, regroup, buy a squad and still be standing.
                72000,
                // How many attackers, by node stage. A stage-4 invasion is twenty bodies plus a
                // Warden, which is emphatically harder than a Minecolonies raid.
                Map.of("2", 6, "3", 12, "4", 20),
                // THE ROSTER, BY STAGE, as entity ids. Defaults answer SCULK.md's open question
                // "whether deeperdarker should supply the mob set" with yes: it ships a full
                // escalation ladder with models and sounds already made, and it is already in
                // the pack as a core mod. An id that does not resolve is SKIPPED, not fatal, so
                // removing that mod degrades an invasion instead of breaking the server.
                Map.of(
                        "2", List.of("deeperdarker:sculk_leech", "deeperdarker:sculk_centipede"),
                        "3", List.of("deeperdarker:sculk_leech", "deeperdarker:sculk_centipede",
                                "deeperdarker:sculk_snapper", "deeperdarker:stalker"),
                        "4", List.of("deeperdarker:sculk_snapper", "deeperdarker:stalker",
                                "deeperdarker:shattered")),
                // One Warden at the top stage: the statement, not the bulk of the fight.
                4,
                // How far out from the town hall the wave lands, on the side the node is on.
                48,
                // AN INVASION NEEDS SOMEBODY THERE. Spawning into an empty colony would kill
                // citizens, which FEEDS the node that sent them, entirely while the owner is
                // offline. This pack refuses to punish absence; set false only on a server that
                // wants that spiral.
                true,
                1_500L);

        public static final Codec<Invasions> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.optionalFieldOf("cycle_ticks", FALLBACK.cycleTicks)
                        .forGetter(Invasions::cycleTicks),
                Codec.INT.optionalFieldOf("min_stage", FALLBACK.minStage)
                        .forGetter(Invasions::minStage),
                Codec.INT.optionalFieldOf("cooldown_ticks", FALLBACK.cooldownTicks)
                        .forGetter(Invasions::cooldownTicks),
                Codec.unboundedMap(Codec.STRING, Codec.INT)
                        .optionalFieldOf("pack_by_stage", FALLBACK.packByStage)
                        .forGetter(Invasions::packByStage),
                Codec.unboundedMap(Codec.STRING, Codec.STRING.listOf())
                        .optionalFieldOf("roster_by_stage", FALLBACK.rosterByStage)
                        .forGetter(Invasions::rosterByStage),
                Codec.INT.optionalFieldOf("warden_from_stage", FALLBACK.wardenFromStage)
                        .forGetter(Invasions::wardenFromStage),
                Codec.INT.optionalFieldOf("spawn_radius_blocks", FALLBACK.spawnRadiusBlocks)
                        .forGetter(Invasions::spawnRadiusBlocks),
                Codec.BOOL.optionalFieldOf("require_player_nearby", FALLBACK.requirePlayerNearby)
                        .forGetter(Invasions::requirePlayerNearby),
                // THE LAND GRAB. A successful invasion does not only send mobs - it
                // pushes the node outward, so an empire that keeps getting raided
                // watches the border move rather than just losing citizens.
                //
                // 1,500 is deliberately about three in-game hours of PASSIVE growth on
                // the frontier (5 per cycle x2, 6000 ticks a cycle), so an invasion is
                // the fastest thing that happens to a node by a wide margin, and
                // still only ~75% of the way from stage 1 to stage 2.
                //
                // It cannot run away with the world: the cooldown bounds how often a
                // colony can be invaded at all, and sculk_pressure.safe_radius_blocks
                // stops catalysts entering a town however large the node grows.
                Codec.LONG.optionalFieldOf("invasion_mass_burst", FALLBACK.massBurst)
                        .forGetter(Invasions::massBurst)
        ).apply(instance, Invasions::new));

        public int packFor(int stage) {
            return packByStage.getOrDefault(Integer.toString(stage), 0);
        }

        public List<String> rosterFor(int stage) {
            return rosterByStage.getOrDefault(Integer.toString(stage), List.of());
        }
    }

    // Inputs to the price curve. Read PricingEngine's header before changing any of them —
    // several are load-bearing for the no-arbitrage property, not free tuning knobs.
    //
    // `targetDays` and `outflowWindowDays` are no longer read by PricingEngine's own mid()
    // (the "days of supply" term they fed is gone — second patch, 2026-07-29) but stay here
    // because CaravanService's goods-flow matching still uses them for a DIFFERENT purpose
    // (how much of an item counts as "worth a caravan trip") — this record is shared
    // config, not pricing-exclusive. `baselineDemandPerDay` similarly survives purely to
    // scale trade-pressure impact per unit (PricingEngine.demandPerDay), not to drive price.
    public record Defaults(
            double spread,
            double tradeImpact,
            double targetDays,
            double baselineDemandPerDay,
            double outflowWindowDays,
            double floorMultiplier,
            double ceilingMultiplier,
            long pressureHalfLifeTicks,
            double projectMultiplier,
            double roundTripMargin,
            double activityPriceWeight,
            double housingPriceWeight) {

        // Retuned 2026-07-29 after a reported (and reproduced) round-trip exploit — see
        // §6.3a. Retuned again the same day (second patch): the stock-vs-demand "days of
        // supply" scarcity term (scarcityElasticity/stockSmoothing) is gone at the user's
        // request, replaced inside the same narrow 0.8..1.4 clamp by gentle activity and
        // population nudges — see PricingEngine's header for the full reasoning.
        public static final Defaults FALLBACK = new Defaults(
                0.30D, 0.04D, 3.0D, 15.0D, 2.0D, 0.80D, 1.40D, 24000L, 2.5D, 1.02D, 0.10D, 0.25D);

        public static final Codec<Defaults> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.optionalFieldOf("spread", FALLBACK.spread).forGetter(Defaults::spread),
                Codec.DOUBLE.optionalFieldOf("trade_impact", FALLBACK.tradeImpact).forGetter(Defaults::tradeImpact),
                Codec.DOUBLE.optionalFieldOf("target_days", FALLBACK.targetDays).forGetter(Defaults::targetDays),
                Codec.DOUBLE.optionalFieldOf("baseline_demand_per_day", FALLBACK.baselineDemandPerDay).forGetter(Defaults::baselineDemandPerDay),
                Codec.DOUBLE.optionalFieldOf("outflow_window_days", FALLBACK.outflowWindowDays).forGetter(Defaults::outflowWindowDays),
                Codec.DOUBLE.optionalFieldOf("floor_multiplier", FALLBACK.floorMultiplier).forGetter(Defaults::floorMultiplier),
                Codec.DOUBLE.optionalFieldOf("ceiling_multiplier", FALLBACK.ceilingMultiplier).forGetter(Defaults::ceilingMultiplier),
                Codec.LONG.optionalFieldOf("pressure_half_life_ticks", FALLBACK.pressureHalfLifeTicks).forGetter(Defaults::pressureHalfLifeTicks),
                Codec.DOUBLE.optionalFieldOf("project_multiplier", FALLBACK.projectMultiplier).forGetter(Defaults::projectMultiplier),
                Codec.DOUBLE.optionalFieldOf("round_trip_margin", FALLBACK.roundTripMargin).forGetter(Defaults::roundTripMargin),
                // How much a settlement's recent trade activity nudges its prices, applied
                // inside the same 0.8..1.4 clamp as everything else. At 0.10, the full
                // activity range (0.15..2.0, same figure that drives passive income) moves
                // price roughly -9% to +10% — a nudge, not a new scarcity curve.
                Codec.DOUBLE.optionalFieldOf("activity_price_weight", FALLBACK.activityPriceWeight)
                        .forGetter(Defaults::activityPriceWeight),
                // Same idea for housing. Weighted higher than activity (0.25 vs 0.10)
                // because the underlying housing factor's own range is narrower (1.0..
                // ~1.8 at defaults) — this keeps the two nudges comparable in size rather
                // than one dwarfing the other.
                Codec.DOUBLE.optionalFieldOf("housing_price_weight", FALLBACK.housingPriceWeight)
                        .forGetter(Defaults::housingPriceWeight)
        ).apply(instance, Defaults::new));
    }

    // Price in coins at exactly `target_days` of supply, before any modifier.
    public record ItemPrice(double base) {
        public static final Codec<ItemPrice> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.fieldOf("base").forGetter(ItemPrice::base)
        ).apply(instance, ItemPrice::new));
    }
}
