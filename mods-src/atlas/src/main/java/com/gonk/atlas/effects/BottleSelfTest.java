package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.content.MessageBottles;
import com.gonk.atlas.content.OceanContent;
import com.gonk.atlas.content.Specialties;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

// Messages in bottles' part of /atlas selftest (#127): the catch chance rises with distance, a
// bottle's cache is always farther out than where it was opened, the cache is laid when its chunk
// loads, and what it holds grows with its distance.
final class BottleSelfTest {
    private BottleSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        try {
            catches(out, level);
            targets(out, level);
            laid(out, level);
            loot(out, level);
        } catch (RuntimeException e) {
            out.add("FAIL  message bottle exception: " + e);
        }
        return out;
    }

    // The chance climbs from chanceNear to chanceFar; a near catch is about one in 300.
    private static void catches(List<String> out, ServerLevel level) {
        final double near = MessageBottles.chance(0);
        final double mid = MessageBottles.chance(AtlasConfig.BOTTLE_FAR_DISTANCE.get() / 2.0);
        final double far = MessageBottles.chance(AtlasConfig.BOTTLE_FAR_DISTANCE.get() * 1.5);
        out.add(check(String.format("bottle chance rises with distance (1 in %.0f near spawn, 1 in %.0f midway, "
                + "1 in %.0f far out)", 1 / near, 1 / mid, 1 / far), near < mid && mid < far
                        && Math.abs(near - AtlasConfig.BOTTLE_CHANCE_NEAR.get()) < 1e-9
                        && Math.abs(far - AtlasConfig.BOTTLE_CHANCE_FAR.get()) < 1e-9));
        final RandomSource rand = RandomSource.create(127);
        final int n = 30000;
        int home = 0;
        int away = 0;
        boolean notes = true;
        final BlockPos far0 = new BlockPos(AtlasConfig.BOTTLE_FAR_DISTANCE.get() + 5000, 63, 0);
        for (int k = 0; k < n; k++) {
            final ItemStack a = MessageBottles.caught(level, new BlockPos(200, 63, 0), rand);
            if (!a.isEmpty()) {
                home++;
                final var data = a.get(DataComponents.CUSTOM_DATA);
                final int note = data == null ? -1 : data.copyTag().getInt("note");
                notes &= a.is(OceanContent.MESSAGE_BOTTLE.get()) && note >= 0 && note < MessageBottles.NOTES;
            }
            if (!MessageBottles.caught(level, far0, rand).isEmpty()) {
                away++;
            }
        }
        final double expect = n * near;
        out.add(check(String.format("%d catches near spawn gave %d bottles (expected about %.0f), far out %d", n, home,
                expect, away), home > expect * 0.6 && home < expect * 1.4 && away > home * 2));
        out.add(check("a caught bottle is a Message in a Bottle with a note in it", home > 0 && notes));
        out.add(MessageBottles.claimsKnown() ? "PASS  thee is here: bottles and caches keep off claimed ground"
                : "SKIP  no bottles inside claims (thee is not installed here, so atlas cannot see claims)");
    }

    // From near spawn and from far out, every cache lies awayMin..awayMax farther out than where
    // the bottle was opened; most of them on land.
    private static void targets(List<String> out, ServerLevel level) {
        final RandomSource rand = RandomSource.create(1270);
        final int lo = AtlasConfig.BOTTLE_AWAY_MIN.get();
        final int hi = Math.max(lo, AtlasConfig.BOTTLE_AWAY_MAX.get());
        final AtlasGeometry g = WorldgenState.geometry();
        final int[][] from = {{0, 0}, {300, -200}, {4000, 2500}, {-18000, 9000}, {35000, -42000}, {-90000, -30000},
                {130000, 5000}};
        int tries = 0;
        int farther = 0;
        int land = 0;
        String worst = "";
        double worstGain = Double.MAX_VALUE;
        double nearOut = 0;
        double farOut = 0;
        for (int[] f : from) {
            final double d0 = Math.hypot(f[0], f[1]);
            for (int k = 0; k < 12; k++) {
                final BlockPos t = MessageBottles.target(level, f[0], f[1], rand);
                final double gain = Math.hypot(t.getX(), t.getZ()) - d0;
                tries++;
                if (gain >= lo - 1 && gain <= hi + 2) {
                    farther++;
                }
                if (gain < worstGain) {
                    worstGain = gain;
                    worst = f[0] + "," + f[1] + " -> " + t.getX() + "," + t.getZ();
                }
                if (g != null && !AtlasGeometry.atSea(g.sample(t.getX(), t.getZ()))) {
                    land++;
                }
                if (f[0] == 0 && f[1] == 0) {
                    nearOut = Math.max(nearOut, Math.hypot(t.getX(), t.getZ()));
                }
                if (f[0] == 130000) {
                    farOut = farOut == 0 ? Math.hypot(t.getX(), t.getZ()) : Math.min(farOut, Math.hypot(t.getX(), t.getZ()));
                }
            }
        }
        out.add(check(String.format("%d of %d bottle caches lie %d-%d blocks farther out than where opened "
                + "(least %.0f: %s)", farther, tries, lo, hi, worstGain, worst), farther == tries));
        out.add(check(land + " of " + tries + " bottle caches on land or a coast", land > tries / 2));
        out.add(check(String.format("a bottle opened far out leads farther than one opened at spawn (%.0f vs %.0f)",
                farOut, nearOut), farOut > nearOut));
    }

    // A bottle opened at spawn: a map whose data holds the X, and a chest at the X once loaded.
    private static void laid(List<String> out, ServerLevel level) {
        final BlockPos spawn = level.getSharedSpawnPos();
        final ItemStack map = MessageBottles.open(level, spawn, 2, level.getRandom());
        final BlockPos x = MessageBottles.target(map);
        if (!map.is(Items.FILLED_MAP) || x == null) {
            out.add("FAIL  opening a bottle gives a map holding its X");
            return;
        }
        final double gain = Math.hypot(x.getX(), x.getZ()) - Math.hypot(spawn.getX(), spawn.getZ());
        out.add(check(String.format("opening a bottle at spawn gives a map to %d, %d (%.0f blocks farther out)",
                x.getX(), x.getZ(), gain), gain >= AtlasConfig.BOTTLE_AWAY_MIN.get() - 1
                        && MessageBottles.waiting(level).contains(x)));
        for (BlockPos spot : MessageBottles.waiting(level)) {
            level.getChunk(spot.getX() >> 4, spot.getZ() >> 4);
        }
        final int waiting = MessageBottles.counts(level)[0];
        final int laid = MessageBottles.lay(level);
        ChestBlockEntity chest = null;
        int y = 0;
        for (y = level.getMaxBuildHeight() - 1; y > level.getMinBuildHeight(); y--) {
            final BlockPos p = new BlockPos(x.getX(), y, x.getZ());
            if (level.getBlockState(p).is(Blocks.CHEST) && level.getBlockEntity(p) instanceof ChestBlockEntity c) {
                chest = c;
                break;
            }
        }
        int stacks = 0;
        if (chest != null) {
            for (int i = 0; i < chest.getContainerSize(); i++) {
                stacks += chest.getItem(i).isEmpty() ? 0 : 1;
            }
        }
        out.add(check("its cache was laid when the chunk loaded (" + laid + " of " + waiting + " waiting; chest at Y "
                + (chest == null ? "none" : y) + " holding " + stacks + " stacks)",
                laid == waiting && chest != null && stacks > 0));
    }

    // Forty caches at each frontier tier: every one holds something, and the farther out the more
    // they hold and the more specialties in it.
    private static void loot(List<String> out, ServerLevel level) {
        final RandomSource rand = RandomSource.create(12700);
        final int[] at = {2000, 35000, 70000, 120000};
        final double[] stacks = new double[at.length];
        final double[] special = new double[at.length];
        boolean all = true;
        final StringBuilder said = new StringBuilder();
        for (int t = 0; t < at.length; t++) {
            final BlockPos pos = new BlockPos(at[t], 70, at[t] / 3);
            boolean tierOk = MessageBottles.tier(pos.getX(), pos.getZ()) == t;
            for (int k = 0; k < 40; k++) {
                final List<ItemStack> got = MessageBottles.contents(level, pos, rand);
                all &= !got.isEmpty();
                stacks[t] += got.size() / 40.0;
                for (ItemStack s : got) {
                    if (s.is(Specialties.TAG)) {
                        special[t] += s.getCount() / 40.0;
                    }
                }
            }
            all &= tierOk;
            final Specialties.Def def = MessageBottles.specialtyNear(pos.getX(), pos.getZ());
            said.append(String.format("%s%dk: %.1f stacks, %.1f %s", t == 0 ? "" : "; ", at[t] / 1000, stacks[t],
                    special[t], def == null ? "specialties (none near)" : def.id()));
        }
        boolean rising = true;
        for (int t = 1; t < at.length; t++) {
            rising &= stacks[t] > stacks[t - 1];
        }
        out.add(check("bottle caches roll at every distance and grow with it (" + said + ")", all && rising));
        out.add(check("far caches carry more specialties than near ones", special[3] > special[0]
                && special[3] >= 4 * 0.99));
    }

    private static String check(String what, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + what;
    }
}
