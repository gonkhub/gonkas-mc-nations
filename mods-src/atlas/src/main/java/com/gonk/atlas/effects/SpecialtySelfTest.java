package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.gonk.atlas.content.Specialties;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

// Regional specialties' part of /atlas selftest (atlas 1.35.0, #104): the table against the preset
// files, the tags, the chances, and that a place only ever yields its own item.
final class SpecialtySelfTest {
    private SpecialtySelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        try {
            table(out);
            presets(out);
            rolls(out);
            blocks(out);
        } catch (RuntimeException e) {
            out.add("FAIL  specialties exception: " + e);
        }
        return out;
    }

    // Every specialty is a registered item of its own, in both tags; every chance is a chance.
    private static void table(List<String> out) {
        final Set<Item> items = new HashSet<>();
        final List<String> bad = new ArrayList<>();
        for (Specialties.Def d : Specialties.all()) {
            final boolean registered = BuiltInRegistries.ITEM.containsKey(d.item().getId());
            if (!registered || !items.add(d.item().get())) {
                bad.add(d.id() + " (not registered, or shared)");
                continue;
            }
            final ItemStack stack = new ItemStack(d.item().get());
            if (!stack.is(Specialties.LUXURY) || !stack.is(Specialties.TAG)) {
                bad.add(d.id() + " (not in thee:luxury_goods and atlas:specialties)");
            }
            if (d.sources().isEmpty()) {
                bad.add(d.id() + " (comes from nothing)");
            }
        }
        out.add(check(Specialties.all().size() + " specialties are registered, each its own item, in both tags"
                + (bad.isEmpty() ? "" : ": " + bad), bad.isEmpty()));
        boolean chances = true;
        for (Specialties.Source s : Specialties.Source.values()) {
            chances &= s.chance > 0 && s.chance <= 1;
        }
        out.add(check("every specialty chance is within 0..1", chances));
    }

    // The presets as loaded: every region preset and every sea type above common has a specialty,
    // under the name the map card shows; common seas have none.
    private static void presets(List<String> out) {
        final RegionRolls rolls = WorldgenState.rolls();
        final SeaRolls seas = WorldgenState.seas();
        if (rolls == null || seas == null) {
            out.add("SKIP  specialties against the presets (no atlas world)");
            return;
        }
        final List<String> bad = new ArrayList<>();
        int n = 0;
        for (RegionPresets.Preset p : rolls.presets().all()) {
            final Specialties.Def d = Specialties.of(p.id());
            if (d == null || d.sea()) {
                bad.add(p.id() + " has none");
            } else if (Specialties.byName(false, p.name()) != d) {
                bad.add(p.id() + " is not found by its name '" + p.name() + "'");
            }
            n++;
        }
        out.add(check(n + " region presets each have a specialty" + (bad.isEmpty() ? "" : ": " + bad),
                bad.isEmpty() && n > 0));
        bad.clear();
        n = 0;
        for (SeaRolls.SeaType t : seas.types()) {
            final Specialties.Def d = Specialties.ofSea(t.id());
            if ("common".equals(t.tier())) {
                if (d != null) {
                    bad.add("common sea " + t.id() + " has one");
                }
                continue;
            }
            if (d == null || !d.sea()) {
                bad.add(t.id() + " has none");
            } else if (Specialties.byName(true, t.name()) != d) {
                bad.add(t.id() + " is not found by its name '" + t.name() + "'");
            }
            n++;
        }
        out.add(check(n + " sea types above common each have a specialty, common seas none"
                + (bad.isEmpty() ? "" : ": " + bad), bad.isEmpty() && n > 0));
        out.add(check("the home waters and a region with no preset have no specialty",
                Specialties.ofSea(SeaRolls.HOME.id()) == null && Specialties.of("") == null
                        && Specialties.of(null) == null && Specialties.ofSea(null) == null));
    }

    // A certain roll (0) in every place, from every source: the place's own item or nothing; and
    // nothing at all where there is no specialty, or when the roll misses.
    private static void rolls(List<String> out) {
        boolean own = true;
        boolean each = true;
        boolean miss = true;
        for (Specialties.Def here : Specialties.all()) {
            boolean any = false;
            for (Specialties.Source s : Specialties.Source.values()) {
                final Item item = Specialties.drop(here, s, 0);
                own &= item == null || item == here.item().get();
                any |= item != null;
                miss &= Specialties.drop(here, s, s.chance) == null && Specialties.drop(here, s, 0.999) == null;
            }
            each &= any;
            // Land specialties never come out of the water, nor sea ones off the land.
            own &= here.sea() == (Specialties.drop(here, Specialties.Source.TRAWL, 0) != null);
            own &= here.sea() == (Specialties.drop(here, Specialties.Source.ROD, 0) != null);
        }
        out.add(check("a place only ever yields its own specialty", own));
        out.add(check("every specialty can be had from at least one source", each));
        out.add(check("a roll at or over the chance yields nothing", miss));
        boolean none = true;
        for (Specialties.Source s : Specialties.Source.values()) {
            none &= Specialties.drop(null, s, 0) == null;
        }
        final var rand = net.minecraft.util.RandomSource.create(104);
        for (String sea : new String[] {null, "home", "quiet", "fishing_banks", "great_desert"}) {
            for (int k = 0; k < 200; k++) {
                none &= Specialties.trawl(sea, rand).isEmpty();
            }
        }
        out.add(check("nothing drops where there is no specialty", none));
        int caught = 0;
        for (int k = 0; k < 4000; k++) {
            final ItemStack stack = Specialties.trawl("maelstrom", rand);
            if (!stack.isEmpty()) {
                caught += stack.is(Specialties.ofSea("maelstrom").item().get()) ? 1 : 10_000;
            }
        }
        out.add(check("a Maelstrom's trawl is its specialty about " + Math.round(Specialties.TRAWL * 100)
                + "% of the time (" + caught + " of 4000)", caught > 4000 * Specialties.TRAWL / 2
                && caught < 4000 * Specialties.TRAWL * 2));
    }

    // What counts as stone and as a harvest.
    private static void blocks(List<String> out) {
        out.add(check("stone, deepslate, an ore, sandstone and packed ice are specialty stone",
                Specialties.stone(Blocks.STONE.defaultBlockState(), null)
                        && Specialties.stone(Blocks.DEEPSLATE.defaultBlockState(), null)
                        && Specialties.stone(Blocks.IRON_ORE.defaultBlockState(), null)
                        && Specialties.stone(Blocks.SANDSTONE.defaultBlockState(), null)
                        && Specialties.stone(Blocks.PACKED_ICE.defaultBlockState(), null)));
        out.add(check("dirt and planks are not, but a region's own stone is",
                !Specialties.stone(Blocks.DIRT.defaultBlockState(), null)
                        && !Specialties.stone(Blocks.OAK_PLANKS.defaultBlockState(), null)
                        && Specialties.stone(Blocks.MUD.defaultBlockState(), Blocks.MUD)));
        final var wheat = Blocks.WHEAT.defaultBlockState();
        out.add(check("only a grown crop is a harvest", Specialties.harvest(wheat) == null
                && Specialties.harvest(wheat.setValue(CropBlock.AGE, 7)) == Specialties.Source.CROP
                && Specialties.harvest(Blocks.SWEET_BERRY_BUSH.defaultBlockState()) == null));
        out.add(check("logs, leaves, flowers, mushrooms, bamboo and pumpkins are told apart",
                Specialties.harvest(Blocks.SPRUCE_LOG.defaultBlockState()) == Specialties.Source.LOG
                        && Specialties.harvest(Blocks.CHERRY_LEAVES.defaultBlockState()) == Specialties.Source.LEAVES
                        && Specialties.harvest(Blocks.POPPY.defaultBlockState()) == Specialties.Source.FLOWER
                        && Specialties.harvest(Blocks.RED_MUSHROOM.defaultBlockState()) == Specialties.Source.MUSHROOM
                        && Specialties.harvest(Blocks.BAMBOO.defaultBlockState()) == Specialties.Source.BAMBOO
                        && Specialties.harvest(Blocks.PUMPKIN.defaultBlockState()) == Specialties.Source.GOURD
                        && Specialties.harvest(Blocks.SHORT_GRASS.defaultBlockState()) == Specialties.Source.GRASS
                        && Specialties.harvest(Blocks.MYCELIUM.defaultBlockState()) == Specialties.Source.SOIL
                        && Specialties.harvest(Blocks.OAK_SAPLING.defaultBlockState()) == null
                        && Specialties.harvest(Blocks.STONE.defaultBlockState()) == null));
    }

    private static String check(String what, boolean ok) {
        return ChitinSelfTest.check(what, ok);
    }
}
