package com.thee.the_e.market;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import com.thee.the_e.theE;

import net.minecraft.core.HolderLookup;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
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
        values = Map.copyOf(resolved);
        stale = false;
        theE.LOGGER.info("[{}] derived prices: {} item(s) valued from {} recipe output(s)",
                theE.MODID, values.size(), byOutput.size());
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
