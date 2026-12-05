package com.gonk.atlas.content;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.gonk.atlas.Atlas;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.neoforged.fml.loading.FMLPaths;

// What a trawl net brings up (#59): config/atlas-trawl.json when it exists, else the jar's
// atlas/trawl_loot.json. The format is described in that file. Read once per server start.
public final class TrawlLoot {
    public enum Tier {
        SHALLOWS, DEEPS, TRENCH;

        static Tier parse(String s) {
            return s == null ? SHALLOWS : valueOf(s.toUpperCase(java.util.Locale.ROOT));
        }
    }

    record Entry(Item item, int min, int max, int weight, Tier from, int enchantLo, int enchantHi,
            float damageLo, float damageHi, String map) {
    }

    record TierDef(int maxWater, int fish, int common, int useful, int treasure, int rare) {
    }

    private static final String DEFAULTS = "/atlas/trawl_loot.json";
    private static final String FILE = "atlas-trawl.json";
    static final String[] CATEGORIES = {"fish", "common", "useful", "treasure", "rare"};

    public final double catchPerBlock;
    public final int cooldownTicks;
    public final int maxFaces;
    public final int freshTicks;
    public final int cell;
    public final int dredgeHeight;
    public final double dredgeShare;
    private final Map<Tier, TierDef> tiers;
    private final Map<String, List<Entry>> pools;

    private TrawlLoot(JsonObject o) {
        catchPerBlock = o.has("catchPerBlock") ? o.get("catchPerBlock").getAsDouble() : 0.001;
        maxFaces = o.has("maxFaces") ? Math.max(1, o.get("maxFaces").getAsInt()) : 5;
        cooldownTicks = (o.has("catchCooldownSeconds") ? o.get("catchCooldownSeconds").getAsInt() : 8) * 20;
        freshTicks = (o.has("freshMinutes") ? o.get("freshMinutes").getAsInt() : 30) * 1200;
        cell = o.has("cell") ? Math.max(8, o.get("cell").getAsInt()) : 32;
        dredgeHeight = o.has("dredgeHeight") ? o.get("dredgeHeight").getAsInt() : 4;
        dredgeShare = o.has("dredgeShare") ? o.get("dredgeShare").getAsDouble() : 0.3;
        tiers = new LinkedHashMap<>();
        final JsonObject t = o.has("tiers") ? o.getAsJsonObject("tiers") : new JsonObject();
        for (Tier tier : Tier.values()) {
            final String name = tier.name().toLowerCase(java.util.Locale.ROOT);
            final JsonObject d = t.has(name) ? t.getAsJsonObject(name) : new JsonObject();
            tiers.put(tier, new TierDef(intOr(d, "maxWater", 999), intOr(d, "fish", 0), intOr(d, "common", 1),
                    intOr(d, "useful", 0),
                    intOr(d, "treasure", 0), intOr(d, "rare", 0)));
        }
        pools = new LinkedHashMap<>();
        final JsonObject p = o.has("pools") ? o.getAsJsonObject("pools") : new JsonObject();
        for (Map.Entry<String, JsonElement> e : p.entrySet()) {
            final List<Entry> list = new ArrayList<>();
            for (JsonElement el : e.getValue().getAsJsonArray()) {
                final Entry entry = entry(el.getAsJsonObject());
                if (entry != null) {
                    list.add(entry);
                }
            }
            pools.put(e.getKey(), List.copyOf(list));
        }
    }

    private static Entry entry(JsonObject o) {
        final ResourceLocation id = ResourceLocation.tryParse(o.get("item").getAsString());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return null;
        }
        final JsonArray en = o.has("enchant") ? o.getAsJsonArray("enchant") : null;
        final JsonArray dmg = o.has("damage") ? o.getAsJsonArray("damage") : null;
        return new Entry(BuiltInRegistries.ITEM.get(id), intOr(o, "min", 1), intOr(o, "max", 1), intOr(o, "weight", 1),
                Tier.parse(o.has("from") ? o.get("from").getAsString() : null),
                en == null ? 0 : en.get(0).getAsInt(), en == null ? 0 : en.get(1).getAsInt(),
                dmg == null ? 0 : dmg.get(0).getAsFloat(), dmg == null ? 0 : dmg.get(1).getAsFloat(),
                map(o));
    }

    // "map": true (or "treasure") is a buried treasure map; "map": "trench" a trench map (#66).
    private static String map(JsonObject o) {
        if (!o.has("map")) {
            return null;
        }
        final var m = o.get("map").getAsJsonPrimitive();
        if (m.isBoolean()) {
            return m.getAsBoolean() ? "treasure" : null;
        }
        return m.getAsString();
    }

    private static int intOr(JsonObject o, String k, int d) {
        return o.has(k) ? o.get(k).getAsInt() : d;
    }

    public Tier tierFor(int water) {
        for (Map.Entry<Tier, TierDef> e : tiers.entrySet()) {
            if (water <= e.getValue().maxWater()) {
                return e.getKey();
            }
        }
        return Tier.TRENCH;
    }

    // The category of one catch, an index into CATEGORIES. `treasureBoost` multiplies treasure and rare.
    public int category(Tier tier, double treasureBoost, RandomSource rand) {
        final TierDef d = tiers.get(tier);
        final double[] w = {d.fish(), d.common(), d.useful(), d.treasure() * treasureBoost, d.rare() * treasureBoost};
        double total = 0;
        for (double v : w) {
            total += v;
        }
        double pick = rand.nextDouble() * total;
        for (int i = 0; i < w.length; i++) {
            pick -= w[i];
            if (pick < 0) {
                return i;
            }
        }
        return 0;
    }

    // One catch from a pool, or EMPTY if the pool has nothing for this tier.
    public ItemStack roll(String pool, Tier tier, ServerLevel level, BlockPos at, RandomSource rand) {
        final List<Entry> list = pools.getOrDefault(pool, List.of());
        int total = 0;
        for (Entry e : list) {
            if (e.from().ordinal() <= tier.ordinal()) {
                total += e.weight();
            }
        }
        if (total <= 0) {
            return ItemStack.EMPTY;
        }
        int pick = rand.nextInt(total);
        for (Entry e : list) {
            if (e.from().ordinal() > tier.ordinal()) {
                continue;
            }
            pick -= e.weight();
            if (pick < 0) {
                return make(e, level, at, rand);
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack make(Entry e, ServerLevel level, BlockPos at, RandomSource rand) {
        if ("trench".equals(e.map())) {
            final ItemStack trench = TrenchMaps.make(level, at, rand);
            return trench.isEmpty() ? treasureMap(level, at) : trench;
        }
        if (e.map() != null) {
            return treasureMap(level, at);
        }
        ItemStack stack = new ItemStack(e.item(), Mth.nextInt(rand, e.min(), Math.max(e.min(), e.max())));
        if (e.enchantHi() > 0) {
            stack = EnchantmentHelper.enchantItem(rand, stack, Mth.nextInt(rand, e.enchantLo(), e.enchantHi()),
                    level.registryAccess(), Optional.empty());
        }
        if (e.damageHi() > 0 && stack.isDamageableItem()) {
            final float share = e.damageLo() + rand.nextFloat() * (e.damageHi() - e.damageLo());
            stack.setDamageValue(Math.min(stack.getMaxDamage() - 1, (int) (stack.getMaxDamage() * share)));
        }
        return stack;
    }

    // A buried treasure map, as a shipwreck's map chest makes one; plain paper if none is in reach.
    // A short search (16 chunks) that may point at a known treasure: vanilla's 50-chunk search
    // skipping known ones is the explorer-map lag spike, and mid-ocean it would search in vain.
    private static ItemStack treasureMap(ServerLevel level, BlockPos at) {
        final BlockPos found = level.findNearestMapStructure(StructureTags.ON_TREASURE_MAPS, at, 16, false);
        if (found == null) {
            return new ItemStack(net.minecraft.world.item.Items.PAPER, 3);
        }
        // No biome preview: it costs about 400 ms of server thread (see TrenchMaps).
        final ItemStack map = MapItem.create(level, found.getX(), found.getZ(), (byte) 1, true, true);
        final Holder<net.minecraft.world.level.saveddata.maps.MapDecorationType> red = MapDecorationTypes.RED_X;
        MapItemSavedData.addTargetDecoration(map, found, "+", red);
        map.set(net.minecraft.core.component.DataComponents.ITEM_NAME,
                net.minecraft.network.chat.Component.translatable("filled_map.buried_treasure"));
        return map;
    }

    public static TrawlLoot load() {
        final Path file = FMLPaths.CONFIGDIR.get().resolve(FILE);
        try {
            if (Files.exists(file)) {
                Atlas.LOGGER.warn("[atlas] {} overrides the jar's trawl loot", file);
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    return new TrawlLoot(JsonParser.parseReader(r).getAsJsonObject());
                }
            }
            try (InputStream in = TrawlLoot.class.getResourceAsStream(DEFAULTS)) {
                if (in == null) {
                    Atlas.LOGGER.error("[atlas] {} is missing from the jar - trawl nets catch nothing", DEFAULTS);
                    return new TrawlLoot(new JsonObject());
                }
                return new TrawlLoot(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                        .getAsJsonObject());
            }
        } catch (Exception e) {
            Atlas.LOGGER.error("[atlas] could not read the trawl loot - trawl nets catch nothing", e);
            return new TrawlLoot(new JsonObject());
        }
    }
}
