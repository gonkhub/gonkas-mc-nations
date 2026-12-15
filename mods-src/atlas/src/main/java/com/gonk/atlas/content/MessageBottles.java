package com.gonk.atlas.content;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.ItemFishedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

// Message in a bottle (#127). A reason to fish far from spawn.
//
// THE CATCH. A rod catch (vanilla's hook and Tide's: both post ItemFishedEvent) or a trawl net's
// catch is, rarely, a sealed bottle instead of / as well as what it was. The chance rises with
// distance from the world's origin, as everything in atlas does: [bottles] chanceNear at the
// centre, chanceFar at farDistance and beyond, straight between. Never inside a claim (thee's,
// when thee is installed; atlas cannot see any other kind).
//
// OPENING. Using the bottle breaks the seal and turns it into a map with a red X, like a trench
// map (TrenchMaps). The X is always FARTHER from the origin than where the bottle was opened:
// awayMin..awayMax blocks further out, roughly the way the opener was already facing from spawn,
// on land or a coast when there is any in reach (else on the sea bed). The spot is kept in the
// map's custom data ("atlas_bottle": x, z) and in this file's save data, so it never moves.
//
// THE CACHE. A chest laid at the X the first time its chunk is loaded with somebody there (as
// trench caches are). What it holds is rolled when it is laid and depends on how far out the X is:
// the loot table atlas:chests/bottle_cache_<tier>, tier 0 inside 30,000 blocks, 1 from 30,000,
// 2 from 60,000, 3 from 100,000 (the frontier distances); and that many plus one regional
// specialties, of the region or sea it lands in or the nearest one around it that has one. Coins
// come from the tables (Numismatics, when installed). A cache that would land on claimed ground
// moves to the nearest open ground instead.
public final class MessageBottles {
    public static final int[] TIERS = {30000, 60000, 100000};
    static final int CHECK_TICKS = 100;
    // Two marked spots are never closer than this.
    static final int APART = 64;
    private static final String DATA = "atlas_bottle_caches";
    static final String TAG = "atlas_bottle";
    // How many handwritten notes the lang file has: item.atlas.message_bottle.note.<0..NOTES-1>.
    public static final int NOTES = 8;

    private MessageBottles() {
    }

    // ---- the catch ----------------------------------------------------------------------

    // The chance a catch this far from the origin is a bottle.
    public static double chance(double distance) {
        final double near = AtlasConfig.BOTTLE_CHANCE_NEAR.get();
        final double far = AtlasConfig.BOTTLE_CHANCE_FAR.get();
        final double t = Mth.clamp(distance / AtlasConfig.BOTTLE_FAR_DISTANCE.get(), 0.0, 1.0);
        return near + (far - near) * t;
    }

    // A fresh sealed bottle with one of the notes in it.
    public static ItemStack bottle(RandomSource rand) {
        final ItemStack stack = new ItemStack(OceanContent.MESSAGE_BOTTLE.get());
        final CompoundTag tag = new CompoundTag();
        tag.putInt("note", rand.nextInt(NOTES));
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    // A bottle for a catch at `at`, or EMPTY: the roll, the overworld, open ground.
    public static ItemStack caught(ServerLevel level, BlockPos at, RandomSource rand) {
        if (level.dimension() != Level.OVERWORLD || rand.nextDouble() >= chance(Math.hypot(at.getX(), at.getZ()))
                || claimed(level, at)) {
            return ItemStack.EMPTY;
        }
        // Where it was caught goes in the bottle: the cache is worked out from there, not from
        // wherever it is opened. Up to 1.38 a bottle fished by spawn and carried out to 100k
        // opened into a tier-3 cache, which turned "a reason to fish far" upside down.
        final ItemStack stack = bottle(rand);
        final CompoundTag tag = stack.get(DataComponents.CUSTOM_DATA).copyTag();
        tag.putInt("x", at.getX());
        tag.putInt("z", at.getZ());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    // Where `stack` was caught, or `fallback` for a bottle that does not say (one from a
    // command or the creative tab).
    static BlockPos origin(ItemStack stack, BlockPos fallback) {
        final CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        final CompoundTag tag = data == null ? null : data.copyTag();
        return tag == null || !tag.contains("x") ? fallback
                : new BlockPos(tag.getInt("x"), fallback.getY(), tag.getInt("z"));
    }

    // A rod catch. The event's own list is a copy, so the bottle lands at the angler's feet.
    public static void onFished(ItemFishedEvent event) {
        if (event.isCanceled() || !(event.getEntity() instanceof ServerPlayer p) || p instanceof FakePlayer
                || p.isCreative() || p.isSpectator() || !(p.level() instanceof ServerLevel level)) {
            return;
        }
        final ItemStack stack = caught(level, event.getHookEntity().blockPosition(), p.getRandom());
        if (!stack.isEmpty()) {
            p.spawnAtLocation(stack);
        }
    }

    // ---- opening ------------------------------------------------------------------------

    // Where a bottle opened at (x, z) leads: further out by awayMin..awayMax, within about 40
    // degrees of straight out from the origin, on land if any of the tries finds it. Pure: marks
    // nothing. Not inside a claim when the spot's chunk is loaded and thee can say so.
    public static BlockPos target(ServerLevel level, int x, int z, RandomSource rand) {
        final double from = Math.hypot(x, z);
        final double out = from < 64 ? rand.nextDouble() * Math.PI * 2 : Math.atan2(z, x);
        final int lo = AtlasConfig.BOTTLE_AWAY_MIN.get();
        final int hi = Math.max(lo, AtlasConfig.BOTTLE_AWAY_MAX.get());
        final AtlasGeometry g = WorldgenState.geometry();
        final Marks marks = marks(level);
        BlockPos sea = null;
        for (int attempt = 0; attempt < 48; attempt++) {
            final double angle = out + Mth.clamp(rand.nextGaussian() * 0.35, -0.7, 0.7);
            final double r = from + Mth.nextInt(rand, lo, hi);
            final int tx = (int) Math.round(Math.cos(angle) * r);
            final int tz = (int) Math.round(Math.sin(angle) * r);
            // Rounding can pull a point a block inward; never closer than `lo` further out.
            if (Math.hypot(tx, tz) < from + lo || marks.near(tx, tz)) {
                continue;
            }
            final BlockPos spot = new BlockPos(tx, 0, tz);
            if (level.hasChunk(tx >> 4, tz >> 4) && claimed(level, spot)) {
                continue;
            }
            if (g == null || !AtlasGeometry.atSea(g.sample(tx, tz))) {
                return spot;
            }
            if (sea == null) {
                sea = spot;
            }
        }
        if (sea != null) {
            return sea;
        }
        // Everything near was taken: straight out, at the far end.
        final double r = from + hi;
        return new BlockPos((int) Math.round(Math.cos(out) * r), 0, (int) Math.round(Math.sin(out) * r));
    }

    // Breaks the seal of a bottle opened at `at`: the map to its cache, the cache marked to be
    // laid. EMPTY outside the overworld.
    public static ItemStack open(ServerLevel level, BlockPos at, int note, RandomSource rand) {
        if (level.dimension() != Level.OVERWORLD) {
            return ItemStack.EMPTY;
        }
        final BlockPos spot = target(level, at.getX(), at.getZ(), rand);
        final Marks marks = marks(level);
        marks.pending.add(spot.asLong());
        marks.setDirty();
        // No biome preview: it costs about 400 ms of server thread (see TrenchMaps).
        final ItemStack map = MapItem.create(level, spot.getX(), spot.getZ(), (byte) 1, true, true);
        MapItemSavedData.addTargetDecoration(map, spot, "+", MapDecorationTypes.RED_X);
        map.set(DataComponents.ITEM_NAME, Component.translatable("item.atlas.bottle_map"));
        map.set(DataComponents.LORE, new ItemLore(List.of(Component.translatable(noteKey(note))
                .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC))));
        final CompoundTag tag = new CompoundTag();
        final CompoundTag where = new CompoundTag();
        where.putInt("x", spot.getX());
        where.putInt("z", spot.getZ());
        where.putInt("fromX", at.getX());
        where.putInt("fromZ", at.getZ());
        tag.put(TAG, where);
        map.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        Atlas.LOGGER.debug("[atlas] message bottle opened at {}: cache at {}", at, spot);
        return map;
    }

    // The X a bottle map leads to, or null for any other stack.
    public static BlockPos target(ItemStack map) {
        final CustomData data = map.get(DataComponents.CUSTOM_DATA);
        if (data == null || !data.contains(TAG)) {
            return null;
        }
        final CompoundTag where = data.copyTag().getCompound(TAG);
        return new BlockPos(where.getInt("x"), 0, where.getInt("z"));
    }

    static String noteKey(int note) {
        return "item.atlas.message_bottle.note." + Math.floorMod(note, NOTES);
    }

    static int note(ItemStack stack) {
        final CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? 0 : data.copyTag().getInt("note");
    }

    // ---- the cache ----------------------------------------------------------------------

    // The frontier tier of a spot: 0 inside 30,000 blocks, up to 3 past 100,000.
    public static int tier(int x, int z) {
        final double d = Math.hypot(x, z);
        int t = 0;
        for (int from : TIERS) {
            if (d >= from) {
                t++;
            }
        }
        return t;
    }

    static ResourceKey<LootTable> table(int tier) {
        return ResourceKey.create(Registries.LOOT_TABLE,
                ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "chests/bottle_cache_" + tier));
    }

    // What a cache at `at` holds: its tier's table, and tier + 1 specialties (one more, by chance)
    // of the place it is in or the nearest place around it with one.
    public static List<ItemStack> contents(ServerLevel level, BlockPos at, RandomSource rand) {
        final int tier = tier(at.getX(), at.getZ());
        final List<ItemStack> out = new ArrayList<>();
        final LootTable loot = level.getServer().reloadableRegistries().getLootTable(table(tier));
        final LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(at))
                .create(LootContextParamSets.CHEST);
        out.addAll(loot.getRandomItems(params, rand));
        final Specialties.Def def = specialtyNear(at.getX(), at.getZ());
        if (def != null) {
            final int n = tier + 1 + (rand.nextFloat() < 0.5f ? 1 : 0);
            out.add(new ItemStack(def.item().get(), n));
        }
        return out;
    }

    // The specialty of the region or sea at (x, z); else of the nearest one with a specialty within
    // 4,000 blocks, looked for ring by ring. Null when there is none (the starter continent and its
    // home waters are wide).
    public static Specialties.Def specialtyNear(int x, int z) {
        final Specialties.Def here = specialtyAt(x, z);
        if (here != null) {
            return here;
        }
        for (int r = 250; r <= 4000; r += 250) {
            final int steps = Math.max(8, r / 125);
            for (int k = 0; k < steps; k++) {
                final double a = k * Math.PI * 2 / steps;
                final Specialties.Def d = specialtyAt(x + (int) (Math.cos(a) * r), z + (int) (Math.sin(a) * r));
                if (d != null) {
                    return d;
                }
            }
        }
        return null;
    }

    static Specialties.Def specialtyAt(int x, int z) {
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return null;
        }
        final AtlasGeometry.Sample s = g.sample(x, z);
        if (s.plate() != null && s.d() < 1.05) {
            final RegionRolls.Roll roll = rolls.roll(s.plate(), s.region());
            return roll.preset() == null ? null : Specialties.of(roll.preset().id());
        }
        final SeaRolls seas = WorldgenState.seas();
        final AtlasGeometry.Sea sea = g.sea(x, z, s);
        return sea == null || seas == null ? null : Specialties.ofSea(seas.roll(sea).type().id());
    }

    // Lays the cache at each marked spot whose chunk is loaded.
    public static void onLevelTick(LevelTickEvent.Post e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD
                || level.getGameTime() % CHECK_TICKS != 0) {
            return;
        }
        lay(level);
    }

    // Lays the waiting caches whose chunks are loaded; how many it laid.
    public static int lay(ServerLevel level) {
        final Marks marks = marks(level);
        int laid = 0;
        for (int i = marks.pending.size() - 1; i >= 0; i--) {
            final BlockPos spot = BlockPos.of(marks.pending.get(i));
            if (!level.hasChunk(spot.getX() >> 4, spot.getZ() >> 4)) {
                continue;
            }
            final BlockPos chest = ground(level, open(level, spot));
            place(level, chest, level.getRandom());
            marks.pending.remove(i);
            marks.spent.add(spot.asLong());
            // Spent caches only keep new ones from landing on old ones; the oldest can go.
            while (marks.spent.size() > 4096) {
                marks.spent.remove(0);
            }
            marks.setDirty();
            laid++;
            Atlas.LOGGER.debug("[atlas] message bottle cache laid at {}", chest);
        }
        return laid;
    }

    // The spot itself, or the nearest unclaimed loaded column within 128 blocks of it.
    static BlockPos open(ServerLevel level, BlockPos spot) {
        if (!claimed(level, spot)) {
            return spot;
        }
        for (int r = 16; r <= 128; r += 16) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                final BlockPos p = spot.relative(d, r);
                if (level.hasChunk(p.getX() >> 4, p.getZ() >> 4) && !claimed(level, p)) {
                    return p;
                }
            }
        }
        return spot;
    }

    // Where the chest stands in a column: on the ground under any tree, or on the sea bed.
    public static BlockPos ground(ServerLevel level, BlockPos spot) {
        final BlockPos.MutableBlockPos p = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, spot)
                .mutable();
        while (p.getY() > level.getMinBuildHeight() + 1) {
            final BlockState below = level.getBlockState(p.below());
            if (below.is(BlockTags.LOGS) || below.is(BlockTags.LEAVES) || below.canBeReplaced()
                    && !below.getFluidState().is(FluidTags.WATER)) {
                p.move(0, -1, 0);
                continue;
            }
            break;
        }
        if (level.getFluidState(p).is(FluidTags.WATER)) {
            return TrenchMaps.seabed(level, p.immutable());
        }
        return p.immutable();
    }

    // The chest itself, filled now so what it holds is decided by where it is.
    public static void place(ServerLevel level, BlockPos pos, RandomSource rand) {
        final boolean wet = level.getFluidState(pos).is(FluidTags.WATER);
        level.setBlock(pos, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.Plane.HORIZONTAL.getRandomDirection(rand))
                .setValue(ChestBlock.WATERLOGGED, wet), 2);
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) {
            return;
        }
        final List<Integer> free = new ArrayList<>();
        for (int i = 0; i < chest.getContainerSize(); i++) {
            free.add(i);
        }
        net.minecraft.Util.shuffle(free, rand);
        int next = 0;
        for (ItemStack stack : contents(level, pos, rand)) {
            if (next >= free.size()) {
                break;
            }
            chest.setItem(free.get(next++), stack);
        }
        chest.setChanged();
    }

    // How many caches wait and how many were laid, for the selftest.
    public static int[] counts(ServerLevel level) {
        final Marks marks = marks(level);
        return new int[] {marks.pending.size(), marks.spent.size()};
    }

    public static List<BlockPos> waiting(ServerLevel level) {
        final List<BlockPos> out = new ArrayList<>();
        for (long l : marks(level).pending) {
            out.add(BlockPos.of(l));
        }
        return out;
    }

    // ---- claims (thee) ------------------------------------------------------------------

    private static volatile MethodHandle covers;
    private static volatile boolean looked;

    // Claimed ground, as thee's Claims.covers says. False without thee, or if it cannot be asked.
    public static boolean claimed(ServerLevel level, BlockPos pos) {
        final MethodHandle h = handle();
        if (h == null) {
            return false;
        }
        try {
            return (boolean) h.invokeExact((Level) level, pos);
        } catch (Throwable t) {
            return false;
        }
    }

    // Whether thee is here to be asked.
    public static boolean claimsKnown() {
        return handle() != null;
    }

    private static MethodHandle handle() {
        if (!looked) {
            looked = true;
            if (ModList.get().isLoaded("thee")) {
                try {
                    covers = MethodHandles.publicLookup().findStatic(
                            Class.forName("com.thee.the_e.settlement.Claims"), "covers",
                            MethodType.methodType(boolean.class, Level.class, BlockPos.class));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Atlas.LOGGER.warn("[atlas] cannot ask thee about claims; bottles ignore them", e);
                }
            }
        }
        return covers;
    }

    // ---- save data ----------------------------------------------------------------------

    static Marks marks(ServerLevel level) {
        return level.getServer().overworld().getDataStorage()
                .computeIfAbsent(new SavedData.Factory<>(Marks::new, Marks::load, null), DATA);
    }

    static final class Marks extends SavedData {
        final List<Long> pending = new ArrayList<>();
        final List<Long> spent = new ArrayList<>();

        boolean near(int x, int z) {
            return near(pending, x, z) || near(spent, x, z);
        }

        private static boolean near(List<Long> list, int x, int z) {
            for (long l : list) {
                final BlockPos p = BlockPos.of(l);
                if (Math.abs(p.getX() - x) < APART && Math.abs(p.getZ() - z) < APART) {
                    return true;
                }
            }
            return false;
        }

        static Marks load(CompoundTag tag, HolderLookup.Provider registries) {
            final Marks m = new Marks();
            for (long l : tag.getLongArray("pending")) {
                m.pending.add(l);
            }
            for (long l : tag.getLongArray("spent")) {
                m.spent.add(l);
            }
            return m;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            tag.put("pending", new LongArrayTag(pending));
            tag.put("spent", new LongArrayTag(spent));
            return tag;
        }
    }

    // ---- the item -----------------------------------------------------------------------

    public static final class BottleItem extends Item {
        public BottleItem(Properties properties) {
            super(properties);
        }

        @Override
        public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            final ItemStack held = player.getItemInHand(hand);
            if (!(level instanceof ServerLevel server)) {
                return InteractionResultHolder.sidedSuccess(held, true);
            }
            final ItemStack map = open(server, origin(held, player.blockPosition()), note(held), player.getRandom());
            if (map.isEmpty()) {
                player.displayClientMessage(Component.translatable("item.atlas.message_bottle.nowhere"), true);
                return InteractionResultHolder.fail(held);
            }
            level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.GLASS_BREAK,
                    SoundSource.PLAYERS, 0.7f, 1.2f);
            player.awardStat(net.minecraft.stats.Stats.ITEM_USED.get(this));
            // shrink, not consume: consume leaves a creative player's stack whole, and every
            // opening adds a cache mark the world keeps.
            held.shrink(1);
            if (held.isEmpty()) {
                return InteractionResultHolder.success(map);
            }
            if (!player.getInventory().add(map)) {
                player.drop(map, false);
            }
            return InteractionResultHolder.success(held);
        }

        @Override
        public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tip, TooltipFlag flag) {
            tip.add(Component.translatable(noteKey(note(stack))).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
            tip.add(Component.translatable("item.atlas.message_bottle.hint").withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
