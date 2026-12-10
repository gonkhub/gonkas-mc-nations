package com.gonk.atlas.content;

import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.effects.RegionTicker;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.MushroomBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.TallGrassBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.ItemAbilities;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.ItemFishedEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// Regional specialties (atlas 1.35.0, #104). Every region preset and every sea type above common
// yields one luxury item that is found nowhere else. Colonies want them: thee knows them only by
// the item tag thee:luxury_goods (data/thee/tags/item), so nothing here depends on thee.
//
// WHERE. By where the PLAYER is: the preset region or sea type RegionTicker last found them in
// (looked up once a second, kept in its State), so a block break or a kill costs one map read
// before anything else. The starter continent, ordinary regions, the home waters and common seas
// have no specialty and nothing ever drops there. A trawl net has no player: it uses the sea
// under the net, as it does for a Maelstrom's treasure.
//
// HOW. Each specialty names the sources it comes from; one chance per source, below:
//
//   STONE              breaking stone or ore (the block tag atlas:specialty_stone, or the stone the
//                      region itself rolled)
//   LOG, CROP, LEAVES  breaking a log, a mature crop (or a pumpkin or melon), leaves, a flower,
//   and the plants     grass, a mushroom, bamboo, roots, soil - whichever the specialty lists
//   MONSTER, ANIMAL    a player killing one
//   SHEAR              a player shearing a sheep that has its wool
//   TRAWL              a trawl net's catch is the specialty instead (TrawlNet)
//   ROD                a rod catch adds one, vanilla's hook and Tide's alike: both post
//                      ItemFishedEvent
//
// Never in creative, never for a fake player (a Create deployer has no region state). A block a
// player placed cannot be told from a natural one, so it counts.
public final class Specialties {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Atlas.MODID);

    // The chance of one specialty per event, by source.
    public static final double MINING = 0.015;
    public static final double LOGS = 0.03;
    public static final double CROPS = 0.04;
    public static final double PLANTS = 0.015;
    public static final double HUNT = 0.06;
    public static final double TRAWL = 0.06;
    public static final double ROD = 0.05;

    public enum Source {
        STONE(MINING), LOG(LOGS), CROP(CROPS), GOURD(CROPS), LEAVES(PLANTS), FLOWER(PLANTS), GRASS(PLANTS),
        MUSHROOM(PLANTS), SOIL(PLANTS), BAMBOO(PLANTS), ROOTS(PLANTS), PLANT(PLANTS), MONSTER(HUNT), ANIMAL(HUNT),
        SHEAR(HUNT), TRAWL(Specialties.TRAWL), ROD(Specialties.ROD);

        public final double chance;

        Source(double chance) {
            this.chance = chance;
        }
    }

    // `place` is the region preset's id, or the sea type's when `sea`; `placeName` its display name
    // as the preset files give it, which is what the map card knows the place by.
    public record Def(String id, String place, boolean sea, String placeName, String tier, Set<Source> sources,
            DeferredItem<Item> item) {
        public boolean from(Source source) {
            return sources.contains(source);
        }
    }

    public static final TagKey<Item> TAG = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "specialties"));
    public static final TagKey<Item> LUXURY = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath("thee", "luxury_goods"));
    // Stone and ore a miner breaks: the common stone and ore tags, and the late stones a preset
    // may be made of (sandstone, terracotta, ice, blackstone, prismarine, end stone).
    public static final TagKey<Block> STONE = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "specialty_stone"));

    private static final Map<String, Def> REGIONS = new LinkedHashMap<>();
    private static final Map<String, Def> SEAS = new LinkedHashMap<>();
    private static final Map<String, Def> BY_NAME = new LinkedHashMap<>();

    private static final Set<Source> MINE = EnumSet.of(Source.STONE);
    private static final Set<Source> KILL = EnumSet.of(Source.MONSTER);
    private static final Set<Source> HERD = EnumSet.of(Source.ANIMAL);
    private static final Set<Source> FLOCK = EnumSet.of(Source.ANIMAL, Source.SHEAR);
    private static final Set<Source> WATER = EnumSet.of(Source.TRAWL, Source.ROD);
    // Anything that grows.
    private static final Set<Source> GROWTH = EnumSet.of(Source.LOG, Source.CROP, Source.GOURD, Source.LEAVES,
            Source.FLOWER, Source.GRASS, Source.MUSHROOM, Source.BAMBOO, Source.ROOTS, Source.PLANT);

    static {
        region("great_desert", "Great Desert", "common", "desert_glass", MINE);
        region("red_mesa", "Red Mesa", "common", "mesa_ochre", MINE);
        region("endless_taiga", "Endless Taiga", "common", "taiga_resin", EnumSet.of(Source.LOG));
        region("drowned_coast", "Drowned Coast", "common", "marsh_salt", MINE);
        region("bamboo_wilds", "Bamboo Wilds", "common", "wild_silk", EnumSet.of(Source.LEAVES, Source.BAMBOO));
        region("golden_meadows", "Golden Meadows", "common", "meadow_wax",
                EnumSet.of(Source.CROP, Source.FLOWER, Source.GRASS));
        region("mushroom_lowlands", "Mushroom Lowlands", "uncommon", "lowland_truffle",
                EnumSet.of(Source.MUSHROOM, Source.SOIL));
        region("frozen_wastes", "Frozen Wastes", "uncommon", "everfrost", MINE);
        region("cherry_court", "Cherry Court", "uncommon", "blossom_perfume",
                EnumSet.of(Source.LEAVES, Source.FLOWER));
        region("ashlands", "Ashlands", "uncommon", "ash_opal", MINE);
        region("witchwater_bog", "Witchwater Bog", "uncommon", "witchroot", GROWTH);
        region("glass_coast", "Glass Coast", "uncommon", "coast_crystal", MINE);
        region("redwood_giants", "Redwood Giants", "uncommon", "redwood_burl", EnumSet.of(Source.LOG));
        region("hot_springs", "Hot Springs", "uncommon", "spring_salts", MINE);
        region("vineyard_hills", "Vineyard Hills", "uncommon", "vineyard_reserve", EnumSet.of(Source.CROP));
        region("rootworld", "Rootworld", "rare", "root_amber", EnumSet.of(Source.LOG, Source.ROOTS));
        region("ghost_orchard", "Ghost Orchard", "rare", "ghost_apple", EnumSet.of(Source.LEAVES));
        region("big_pumpkin", "The Big Pumpkin", "rare", "giants_seed", EnumSet.of(Source.GOURD));
        region("the_overgrowth", "The Overgrowth", "rare", "overgrowth_orchid", GROWTH);
        region("bone_fields", "Bone Fields", "rare", "scrimshaw", KILL);
        region("slime_shire", "Slime Shire", "rare", "shire_gel", KILL);
        region("thunder_steppe", "Thunder Steppe", "rare", "fulgurite", MINE);
        // Llamas cannot be sheared, so the wool comes off a kill.
        region("llama_kingdom", "Llama Kingdom", "rare", "royal_llama_wool", HERD);
        region("sheep_storm", "Sheep Storm", "rare", "storm_fleece", FLOCK);
        region("wrong_dimension", "The Wrong Dimension", "legendary", "void_pearl", KILL);
        region("inverted_ocean", "Inverted Ocean", "legendary", "land_coral", MINE);
        region("cake_plateau", "Cake Plateau", "legendary", "plateau_sugar", GROWTH);
        region("lost_world", "The Lost World", "legendary", "primeval_amber", MINE);
        region("tainted_lands", "The Tainted Lands", "legendary", "cleansed_taint", KILL);
        region("toxic_barrens", "The Toxic Barrens", "legendary", "barrens_glass", MINE);
        region("magnetic_highlands", "The Magnetic Highlands", "legendary", "lodestone_heart", MINE);

        sea("squall", "Squall Sea", "uncommon", "storm_glass");
        sea("glowing", "Glowing Sea", "uncommon", "lumen_oil");
        sea("dolphin", "Dolphin Sea", "uncommon", "songshell");
        sea("drowned", "Drowned Sea", "uncommon", "sunken_coin");
        sea("frozen", "Frozen Sea", "uncommon", "ice_pearl");
        sea("treasure", "Treasure Sea", "rare", "tide_gold");
        sea("witchwater", "Witchwater Sea", "rare", "witchwater_vial");
        sea("deeplings", "Deepling Sea", "rare", "deepling_idol");
        sea("deep_ones", "Deep One Sea", "rare", "abyssal_tablet");
        sea("abyss", "Abyss", "rare", "black_pearl");
        sea("coral", "Coral Sea", "rare", "coral_rose");
        sea("halcyon", "Halcyon Sea", "legendary", "halcyon_feather");
        sea("maelstrom", "Maelstrom", "legendary", "storm_pearl");
    }

    private Specialties() {
    }

    private static void region(String place, String name, String tier, String id, Set<Source> sources) {
        add(REGIONS, place, false, name, tier, id, sources);
    }

    private static void sea(String place, String name, String tier, String id) {
        add(SEAS, place, true, name, tier, id, WATER);
    }

    private static void add(Map<String, Def> into, String place, boolean sea, String name, String tier, String id,
            Set<Source> sources) {
        final Rarity rarity = switch (tier) {
            case "uncommon" -> Rarity.UNCOMMON;
            case "rare" -> Rarity.RARE;
            case "legendary" -> Rarity.EPIC;
            default -> Rarity.COMMON;
        };
        final DeferredItem<Item> item = ITEMS.register(id, () -> new SpecialtyItem(new Item.Properties().rarity(rarity)));
        final Def def = new Def(id, place, sea, name, tier, Set.copyOf(sources), item);
        into.put(place, def);
        BY_NAME.put((sea ? "sea:" : "land:") + name, def);
    }

    // The item says where it is from: item.atlas.<id>.desc in the lang file.
    private static final class SpecialtyItem extends Item {
        SpecialtyItem(Properties properties) {
            super(properties);
        }

        @Override
        public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tip, TooltipFlag flag) {
            tip.add(Component.translatable(getDescriptionId() + ".desc").withStyle(ChatFormatting.GRAY));
        }
    }

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        modBus.addListener(Specialties::tabs);
    }

    private static void tabs(BuildCreativeModeTabContentsEvent e) {
        if (e.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            all().forEach(d -> e.accept(d.item().get()));
        }
    }

    // ---- lookups ------------------------------------------------------------------------

    // The specialty of a region preset by its id, null for none (and for a null or empty id).
    public static Def of(String preset) {
        return preset == null ? null : REGIONS.get(preset);
    }

    // The specialty of a sea type by its id, null for the home waters and the common seas.
    public static Def ofSea(String type) {
        return type == null ? null : SEAS.get(type);
    }

    // By the display name the map card carries (RegionInfo#preset), so the card needs no new field.
    public static Def byName(boolean sea, String name) {
        return name == null || name.isEmpty() ? null : BY_NAME.get((sea ? "sea:" : "land:") + name);
    }

    public static Collection<Def> regions() {
        return REGIONS.values();
    }

    public static Collection<Def> seas() {
        return SEAS.values();
    }

    public static List<Def> all() {
        final List<Def> out = new java.util.ArrayList<>(REGIONS.values());
        out.addAll(SEAS.values());
        return out;
    }

    // ---- the roll -----------------------------------------------------------------------

    // The one place a specialty is decided. `here` is the specialty of the place the event
    // happened in (null for none); `roll` is a fresh 0..1 draw. Only ever answers with `here`'s
    // own item, so nothing can drop outside its home.
    public static Item drop(Def here, Source source, double roll) {
        return here != null && source != null && here.from(source) && roll < source.chance ? here.item().get() : null;
    }

    private static ItemStack rolled(Def here, Source source, RandomSource rand) {
        if (here == null || source == null || !here.from(source)) {
            return ItemStack.EMPTY;
        }
        final Item item = drop(here, source, rand.nextDouble());
        return item == null ? ItemStack.EMPTY : new ItemStack(item);
    }

    // A trawl catch in a sea of this type: the specialty, or EMPTY for the net's usual catch.
    public static ItemStack trawl(String seaType, RandomSource rand) {
        return rolled(ofSea(seaType), Source.TRAWL, rand);
    }

    // Stone or ore. `regionStone` is the stone the player's region rolled, null for plain stone.
    public static boolean stone(BlockState state, Block regionStone) {
        return state.is(STONE) || regionStone != null && state.is(regionStone);
    }

    // What breaking this block harvests, null for nothing a specialty comes from. A crop counts
    // only when it is fully grown.
    public static Source harvest(BlockState state) {
        final Block block = state.getBlock();
        if (state.is(BlockTags.LOGS)) {
            return Source.LOG;
        }
        if (state.is(BlockTags.LEAVES)) {
            return Source.LEAVES;
        }
        if (block == Blocks.PUMPKIN || block == Blocks.MELON) {
            return Source.GOURD;
        }
        if (block == Blocks.BAMBOO || block == Blocks.BAMBOO_SAPLING) {
            return Source.BAMBOO;
        }
        if (block == Blocks.MANGROVE_ROOTS || block == Blocks.MUDDY_MANGROVE_ROOTS || block == Blocks.HANGING_ROOTS
                || block == Blocks.ROOTED_DIRT) {
            return Source.ROOTS;
        }
        if (block instanceof MushroomBlock || block instanceof HugeMushroomBlock) {
            return Source.MUSHROOM;
        }
        if (state.is(BlockTags.SAPLINGS)) {
            return null;
        }
        if (block instanceof CropBlock crop) {
            return crop.isMaxAge(state) ? Source.CROP : null;
        }
        if (block instanceof BushBlock || block instanceof CocoaBlock) {
            // Berry bushes, nether wart, cocoa and other mods' bush crops: grown when `age` is at its top.
            for (Property<?> p : state.getProperties()) {
                if (p instanceof IntegerProperty age && "age".equals(p.getName())) {
                    return state.getValue(age) >= java.util.Collections.max(age.getPossibleValues()) ? Source.CROP
                            : null;
                }
            }
        }
        if (state.is(BlockTags.FLOWERS)) {
            return Source.FLOWER;
        }
        if (block instanceof TallGrassBlock || block instanceof DoublePlantBlock) {
            return Source.GRASS;
        }
        if (block instanceof BushBlock || block instanceof VineBlock || block instanceof SugarCaneBlock) {
            return Source.PLANT;
        }
        if (state.is(BlockTags.DIRT)) {
            return Source.SOIL;
        }
        return null;
    }

    // ---- events -------------------------------------------------------------------------

    // The specialty where a real, non-creative player in the overworld stands; null otherwise.
    private static Def here(Object player) {
        if (!(player instanceof ServerPlayer p) || p instanceof FakePlayer || p.isCreative() || p.isSpectator()
                || p.level().dimension() != Level.OVERWORLD) {
            return null;
        }
        return RegionTicker.specialtyOf(p);
    }

    // Mining and harvesting. Listened for at LOWEST, so a break another mod cancels never drops.
    public static void onBreak(BlockEvent.BreakEvent event) {
        final Def here = here(event.getPlayer());
        if (here == null || here.sea() || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final BlockState state = event.getState();
        final Source source;
        if (here.from(Source.STONE)) {
            source = stone(state, RegionTicker.stoneOf((ServerPlayer) event.getPlayer())) ? Source.STONE : null;
        } else {
            source = harvest(state);
        }
        final ItemStack stack = rolled(here, source, level.getRandom());
        if (!stack.isEmpty()) {
            Block.popResource(level, event.getPos(), stack);
        }
    }

    // Hunting: a player's kill.
    public static void onDeath(LivingDeathEvent event) {
        final Def here = here(event.getSource().getEntity());
        if (here == null || here.sea()) {
            return;
        }
        final LivingEntity dead = event.getEntity();
        final Source source = dead instanceof Enemy ? Source.MONSTER : dead instanceof Animal ? Source.ANIMAL : null;
        final ItemStack stack = rolled(here, source, dead.getRandom());
        if (!stack.isEmpty()) {
            dead.spawnAtLocation(stack);
        }
    }

    // Shearing a sheep that has wool to give.
    public static void onShear(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getTarget() instanceof Sheep sheep) || event.getLevel().isClientSide()) {
            return;
        }
        final Def here = here(event.getEntity());
        if (here == null || !here.from(Source.SHEAR) || !sheep.isAlive() || !sheep.readyForShearing()
                || !event.getItemStack().canPerformAction(ItemAbilities.SHEARS_HARVEST)) {
            return;
        }
        final ItemStack stack = rolled(here, Source.SHEAR, sheep.getRandom());
        if (!stack.isEmpty()) {
            sheep.spawnAtLocation(stack, 1.0f);
        }
    }

    // A rod catch at sea. The event's own list is a copy, so the specialty is dropped at the
    // angler's feet rather than added to it.
    public static void onFished(ItemFishedEvent event) {
        final Def here = here(event.getEntity());
        if (here == null || !here.sea()) {
            return;
        }
        final ItemStack stack = rolled(here, Source.ROD, event.getEntity().getRandom());
        if (!stack.isEmpty()) {
            event.getEntity().spawnAtLocation(stack);
        }
    }
}
