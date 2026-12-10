package com.thee.the_e.market;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;

import com.thee.the_e.theE;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.Item;

// Loads every data/<namespace>/market/*.json into the active MarketConfig.
//
// Server-side only and reloadable with /reload, which is what makes price tuning a
// live operation. Held statically because pricing is queried from command and (later)
// menu code that has no clean path to the reload listener instance.
public class MarketData extends SimpleJsonResourceReloadListener {
    private static final Gson GSON = new Gson();

    private static volatile MarketConfig active = MarketConfig.EMPTY;

    public MarketData() {
        super(GSON, "market");
    }

    public static MarketConfig config() {
        return active;
    }

    // What one unit of this item is worth here, before any scarcity or spread. Zero or less
    // means the settlement genuinely does not deal in it — which, with `unlisted.enabled`,
    // now happens only for items that have no price and no recipe reaching a priced one.
    //
    // Three tiers, in order: the curated table wins outright; then the cheapest material
    // content the recipe graph can reach, marked down by `craftDiscount` because a village
    // values raw goods above things made from them (§3.1(d)); then a flat fallback so a
    // player is never simply refused. The discount is applied HERE and only here — see the
    // note in DerivedPrices about why compounding it per recipe step would be wrong.
    // Items a settlement will never deal in at any price (§6.3f). Datapack-editable, so an
    // operator can exclude anything a mod adds that should not be a commodity — the
    // shipped list covers Numismatics' bank and ID cards, which carry account data and
    // would take a player's bank access with them if sold.
    public static final TagKey<Item> NEVER_TRADED =
            TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(theE.MODID, "never_traded"));

    public static double baseFor(Item item) {
        // Currency is checked first and separately from the tag. A tag can be emptied by a
        // badly-written datapack; the coin check cannot, and letting money be sold for
        // money is the one exclusion that must not be overridable.
        if (CoinPurse.isCoin(item) || item.builtInRegistryHolder().is(NEVER_TRADED)) {
            return 0.0D;
        }
        MarketConfig config = active;
        MarketConfig.ItemPrice explicit = config.items().get(item);
        if (explicit != null) {
            return explicit.base();
        }
        // A luxury nobody listed (#104): one price for all of them. No recipe makes one, so the
        // recipe graph has nothing to say and fallback_base would call a pearl worth a spur.
        if (com.thee.the_e.stock.Luxuries.is(item)) {
            return com.thee.the_e.stock.Luxuries.BASE_PRICE;
        }
        MarketConfig.Unlisted unlisted = config.unlisted();
        if (!unlisted.enabled()) {
            return 0.0D;
        }
        OptionalDouble material = DerivedPrices.materialValueOf(item);
        double base = material.isPresent()
                ? material.getAsDouble() * Math.max(0.0D, unlisted.craftDiscount())
                : Math.max(0.0D, unlisted.fallbackBase());
        // Never below what uncrafting it sells for, or buying it to take apart pays (#68).
        // Applied after max_base on purpose: the floor rests on prices already set, and
        // clipping it reopened the hole for anything worth more than the cap.
        base = Math.min(base, Math.max(0.0D, unlisted.maxBase()));
        return Math.max(base, DerivedPrices.uncraftFloorOf(item));
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler) {
        // Sort by id so merge order — and therefore which file's defaults win — is
        // deterministic rather than dependent on filesystem iteration order.
        List<Map.Entry<ResourceLocation, JsonElement>> ordered = new ArrayList<>(files.entrySet());
        ordered.sort(Comparator.comparing(entry -> entry.getKey().toString()));

        MarketConfig merged = MarketConfig.EMPTY;
        int loaded = 0;
        for (Map.Entry<ResourceLocation, JsonElement> entry : ordered) {
            var result = MarketConfig.CODEC.parse(JsonOps.INSTANCE, entry.getValue());
            var parsed = result.resultOrPartial(error ->
                    theE.LOGGER.error("[{}] bad market file {}: {}", theE.MODID, entry.getKey(), error));
            if (parsed.isPresent()) {
                merged = merged.mergedWith(parsed.get());
                loaded++;
            }
        }

        active = merged;
        // Every derived price is a function of these bases, so they are all now wrong.
        // Invalidated rather than rebuilt here: /reload fires this listener before the
        // recipe manager has necessarily finished reloading, so the rebuild is deferred to
        // the first query, by which point both are settled.
        DerivedPrices.invalidate();
        theE.LOGGER.info("[{}] market data loaded: {} file(s), {} priced item(s), target {} days of supply",
                theE.MODID, loaded, merged.items().size(), merged.defaults().targetDays());
    }
}
