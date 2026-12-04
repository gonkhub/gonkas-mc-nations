package com.thee.the_e.market;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import com.thee.the_e.theE;

import net.minecraft.core.HolderLookup;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

// Prices for goods the curated table says nothing about (ECONOMY_DESIGN.md §6.3c).
//
// A settlement has to accept **any** item in the pack, because §6 wants settlements to be
// asynchronous trade posts between players and not merely the simulated economy's shop
// front: one player leaves goods, another buys them later. A hand-written price table of
// 33 entries cannot serve that — the pack has thousands of items.
//
// It also fixes a live bug rather than only adding a feature. `profiles.json` already
// rolls project bills containing diorite, tuff, terracotta and several wools, none of
// which are in `prices.json`, so settlements were demanding goods they were incapable of
// buying and those lines sat permanently "STALLED - none in stock".
//
// **The value of an item is the cheapest material content that can produce it.** Walk the
// recipe graph from the priced items outward: an item's material value is the minimum,
// over every recipe that makes it, of the summed material value of that recipe's
// ingredients, divided by the output count. Minimum rather than average or first-found on
// purpose — it is the conservative choice in every direction. A settlement that undervalues
// something refuses to overpay for it, and an attacker looking for the most flattering
// crafting path finds the cheapest one already picked.
//
// What is deliberately NOT here:
//   - **No discount is applied at this layer.** This returns raw material content; the
//     markdown for being a manufactured good is applied once, at the point of sale, in
//     MarketData.baseFor. Applying it per recursion step instead would compound — an item
//     four crafting steps deep would price at 0.7^4 = 24% of its inputs, which would make
//     every Create intermediate worthless.
//   - **No mod-specific recipe handling.** Only `Recipe#getIngredients` and
//     `#getResultItem` are used, which every vanilla type and most modded ones implement.
//     A recipe that reports no ingredients (Create's sequenced assembly, most notably)
//     simply does not contribute a valuation, and the item falls back.
public final class DerivedPrices {
    // Recipe graphs are wide but shallow; ore -> ingot -> block -> decorative block is
    // four. Ten passes resolves everything reachable with room to spare, and the loop
    // exits early once a pass changes nothing.
    private static final int MAX_PASSES = 10;

    private static volatile Map<Item, Double> values = Map.of();
    private static volatile Map<Item, Double> uncraftFloors = Map.of();
    private static volatile boolean stale = true;

    private DerivedPrices() {
    }

    // Called when the market table reloads (bases changed, so every derived value did too)
    // and when a server starts or stops. Rebuilding is lazy rather than eager because
    // /reload fires this before the recipe manager has necessarily finished its own reload.
    public static void invalidate() {
        stale = true;
    }

    public static OptionalDouble materialValueOf(Item item) {
        if (stale) {
            rebuild();
        }
        Double value = values.get(item);
        return value == null ? OptionalDouble.empty() : OptionalDouble.of(value);
    }

    // The least a settlement may base this item at so that uncrafting it does not pay (#68),
    // already in sale terms (discount applied). Zero when the item has no such floor.
    public static double uncraftFloorOf(Item item) {
        if (stale) {
            rebuild();
        }
        return uncraftFloors.getOrDefault(item, 0.0D);
    }

    private static synchronized void rebuild() {
        if (!stale) {
            return;
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            // No server, no recipes. Leave `stale` set so the next query tries again
            // rather than caching an empty table forever.
            return;
        }

        Map<Item, ItemPriceSource> explicit = new IdentityHashMap<>();
        MarketData.config().items().forEach((item, price) -> explicit.put(item, new ItemPriceSource(price.base())));

        Map<Item, Double> resolved = new IdentityHashMap<>();
        explicit.forEach((item, source) -> resolved.put(item, source.base()));

        // Index recipes by their output, skipping anything that cannot be valued: special
        // (dynamic) recipes have no fixed ingredients, and an explicit price always wins
        // over anything the recipe graph would say.
        HolderLookup.Provider registries = server.registryAccess();
        Map<Item, List<Recipe<?>>> byOutput = new HashMap<>();
        for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            if (recipe.isSpecial()) {
                continue;
            }
            ItemStack result;
            try {
                result = recipe.getResultItem(registries);
            } catch (RuntimeException failure) {
                // Modded recipes can throw here when their result depends on inputs.
                continue;
            }
            if (result == null || result.isEmpty() || result.getCount() <= 0) {
                continue;
            }
            Item output = result.getItem();
            if (output == Items.AIR || explicit.containsKey(output)) {
                continue;
            }
            byOutput.computeIfAbsent(output, key -> new ArrayList<>()).add(recipe);
        }

        for (int pass = 0; pass < MAX_PASSES; pass++) {
            boolean changed = false;
            for (Map.Entry<Item, List<Recipe<?>>> entry : byOutput.entrySet()) {
                Item output = entry.getKey();
                double best = Double.MAX_VALUE;
                for (Recipe<?> recipe : entry.getValue()) {
                    double cost = costOf(recipe, resolved, registries);
                    if (cost >= 0.0D && cost < best) {
                        best = cost;
                    }
                }
                if (best == Double.MAX_VALUE) {
                    continue;
                }
                Double previous = resolved.get(output);
                // Only ever lower an existing valuation. Recipe graphs contain cycles
                // (ingot <-> block, and every "uncrafting" recipe a pack adds), and taking
                // the minimum makes the iteration monotone and therefore convergent.
                if (previous == null || best < previous - 1.0e-6D) {
                    resolved.put(output, best);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }

        explicit.keySet().forEach(resolved::remove);
        Map<Item, Double> floors = uncraftFloors(server, registries, explicit, resolved);
        values = Map.copyOf(resolved);
        uncraftFloors = Map.copyOf(floors);
        stale = false;
        theE.LOGGER.info("[{}] derived prices: {} item(s) valued from {} recipe output(s), {} floored by their uncraft",
                theE.MODID, values.size(), byOutput.size(), uncraftFloors.size());
    }

    // UNCRAFT FLOORS (#68). The craft discount makes crafting UP a loss, but nothing guarded
    // the way back down: iron_block derives to 9 x 170 x 0.7 = 1071 while its nine ingots
    // are based at 1530, so buying a block, uncrafting it and selling the ingots paid out at any
    // stock level. Every storage block and Crabber's Delight barrel had the same shape.
    //
    // The fix prices a derived item at no less than what one crafting-table uncraft of it
    // sells for. Parity, not a margin above: a block and its parts each sit somewhere in the
    // floor..ceiling scarcity band independently, so no single price makes BOTH directions
    // lose in every state (crafting up needs block <= 0.773x parts, uncrafting needs >=
    // 1.29x). At parity the spread absorbs any scarcity gap under ~1.35x either way, which
    // is the same protection a plain buy-and-sell-back gets.
    //
    // Only crafting recipes with exactly one ingredient count. Create's crushing and
    // milling also take one ingredient, but report only their first output and none of its
    // chance, so they would floor items at a yield the machine does not reliably give.
    // Curated prices are never raised: a curated item that sells below its parts is a
    // pricing decision someone made, and is fixed in prices.json, not here.
    private static Map<Item, Double> uncraftFloors(MinecraftServer server, HolderLookup.Provider registries,
            Map<Item, ItemPriceSource> explicit, Map<Item, Double> resolved) {
        MarketConfig.Unlisted unlisted = MarketData.config().unlisted();
        double discount = Math.max(0.0D, unlisted.craftDiscount());
        double cap = Math.max(0.0D, unlisted.maxBase());

        List<Uncraft> uncrafts = new ArrayList<>();
        for (RecipeHolder<?> holder : server.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            Recipe<?> recipe = holder.value();
            if (recipe.isSpecial()) {
                continue;
            }
            ItemStack result;
            List<Ingredient> ingredients;
            try {
                result = recipe.getResultItem(registries);
                ingredients = recipe.getIngredients();
            } catch (RuntimeException failure) {
                continue;
            }
            if (result == null || result.isEmpty() || ingredients == null) {
                continue;
            }
            Ingredient only = null;
            int filled = 0;
            for (Ingredient ingredient : ingredients) {
                if (ingredient != null && !ingredient.isEmpty()) {
                    only = ingredient;
                    filled++;
                }
            }
            if (filled != 1) {
                continue;
            }
            List<Item> inputs = new ArrayList<>();
            for (ItemStack candidate : only.getItems()) {
                Item input = candidate.getItem();
                if (input != Items.AIR && input != result.getItem() && !explicit.containsKey(input)) {
                    inputs.add(input);
                }
            }
            if (!inputs.isEmpty()) {
                uncrafts.add(new Uncraft(inputs, result.getItem(), result.getCount()));
            }
        }

        // Floors chain (a compressed block of blocks floors at nine floored blocks), so this
        // iterates like the main walk, and values only ever rise. A floor is NOT capped at
        // max_base: that cap is for recipe-derived guesses, and a floor is grounded in what
        // the parts are already worth. Capping it is exactly the hole - diamond_block derives
        // to 8100 x 0.7, max_base clips it to 4000, and its nine diamonds are based at 8100.
        // What a cap would guard against here is a single-ingredient conversion loop whose
        // counts multiply (A -> 2 B -> 2 A); that never settles, so anything still rising on
        // the last pass is dropped rather than trusted.
        Map<Item, Double> floors = new IdentityHashMap<>();
        Set<Item> rising = new HashSet<>();
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            rising.clear();
            for (Uncraft uncraft : uncrafts) {
                double yield = saleValue(uncraft.output(), explicit, resolved, floors, discount, cap) * uncraft.count();
                if (yield <= 0.0D) {
                    continue;
                }
                for (Item input : uncraft.inputs()) {
                    double derived = resolved.containsKey(input) ? Math.min(cap, resolved.get(input) * discount) : 0.0D;
                    if (yield > Math.max(derived, floors.getOrDefault(input, 0.0D)) + 1.0e-6D) {
                        floors.put(input, yield);
                        rising.add(input);
                    }
                }
            }
            if (rising.isEmpty()) {
                break;
            }
        }
        if (!rising.isEmpty()) {
            theE.LOGGER.warn("[{}] uncraft floors did not settle for {} item(s), left unfloored (a conversion loop?): {}",
                    theE.MODID, rising.size(), rising);
            rising.forEach(floors::remove);
        }
        return floors;
    }

    // What a settlement's base for this item will be, mirroring MarketData.baseFor without the
    // fallback: an unpriced output is worth nothing to floor against.
    private static double saleValue(Item item, Map<Item, ItemPriceSource> explicit, Map<Item, Double> resolved,
            Map<Item, Double> floors, double discount, double cap) {
        if (CoinPurse.isCoin(item) || item.builtInRegistryHolder().is(MarketData.NEVER_TRADED)) {
            return 0.0D;
        }
        ItemPriceSource curated = explicit.get(item);
        if (curated != null) {
            return curated.base();
        }
        double derived = resolved.containsKey(item) ? Math.min(cap, resolved.get(item) * discount) : 0.0D;
        return Math.max(derived, floors.getOrDefault(item, 0.0D));
    }

    private record Uncraft(List<Item> inputs, Item output, int count) {
    }

    // Total material value of one craft, per unit of output. Negative when any ingredient
    // is not yet valued, which is how a pass reports "come back next time".
    private static double costOf(Recipe<?> recipe, Map<Item, Double> resolved, HolderLookup.Provider registries) {
        List<Ingredient> ingredients;
        ItemStack result;
        try {
            ingredients = recipe.getIngredients();
            result = recipe.getResultItem(registries);
        } catch (RuntimeException failure) {
            return -1.0D;
        }
        if (ingredients == null || ingredients.isEmpty() || result == null || result.getCount() <= 0) {
            return -1.0D;
        }

        double total = 0.0D;
        for (Ingredient ingredient : ingredients) {
            if (ingredient == null || ingredient.isEmpty()) {
                // An empty slot in a shaped recipe, not a missing price.
                continue;
            }
            double cheapest = Double.MAX_VALUE;
            for (ItemStack candidate : ingredient.getItems()) {
                Double value = resolved.get(candidate.getItem());
                if (value != null && value < cheapest) {
                    cheapest = value;
                }
            }
            if (cheapest == Double.MAX_VALUE) {
                return -1.0D;
            }
            total += cheapest;
        }
        return total / result.getCount();
    }

    private record ItemPriceSource(double base) {
    }
}
