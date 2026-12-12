package com.gonk.atlas.net;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.network.FriendlyByteBuf;

// What the map needs to know about one region: names and the icons to draw. Built on the server
// (the name needs the real biome source) and sent to clients on request. `stone` is a block id, or
// empty where the region keeps plain stone.
//
// 1.2.0 dropped the main biome. The card showed it as if it described the region ("Maple
// Forest"), when a region is often three or four biomes and half of it can be something else
// entirely. It is still used, server side only, to pick the noun in the region's name - and, from
// 1.4.0, the one-word `kind` ("Taiga") the continent card summarises each region with.
//
// `preset` is the region preset's display name and `tier` its rarity ("Great Desert",
// "Common"), both empty for a region that rolled none (#10).
//
// 1.4.0 (#18): who discovered the region and its continent - the first player to set foot there.
// `*FinderId` is that player's UUID as a string and `*Finder` their name, both empty while nobody
// has. The client compares the id with its own player to decide whether the name is editable;
// the server checks again on every rename, so the client's say-so is never trusted.
//
// 1.6.0 (#40-#42): the region's trait names, hazard and boon ids (EffectInfo names them), and the
// enemy level range (levelMin/levelMax, -1 when there is none to show). Intruders and preset
// wanderers are in `monsters`/`creatures` like any other mob.
//
// 1.7.0 (#48): `monsterCap`, the region's monster-cap multiplier (1 = vanilla), so the card can
// say whether enemies spawn at a low, normal or high rate there.
//
// 1.23.0 (#99): `frontier`, the name of the continent's frontier tier ("Wilds"), empty for land
// with none and for seas.
public record RegionInfo(int i, int j, int region, String continent, String name, String stone,
        List<Entry> ores, List<Entry> plants, List<Entry> trees, List<Entry> monsters, List<Entry> creatures,
        String preset, String tier, String kind, String continentFinder, String continentFinderId,
        String regionFinder, String regionFinderId, List<String> traits, List<String> hazards, List<String> boons,
        int levelMin, int levelMax, float monsterCap, String frontier) {

    // `id` is an item id for ores, plants and trees (a tree's is its log) and an entity type id
    // for mobs. A universal tree is never abundant.
    public record Entry(String id, boolean abundant) {
    }

    // The `region` a sea's info carries (#58): i and j are then the sea's cell. Continents have at
    // most six regions, so 15 never names one.
    public static final int SEA = 15;

    // In a rename only (1.38.0, #87): the OCEAN the sea cell i, j lies in. Never the `region` of an
    // info. A server from before 1.38.0 takes it for a region its continent does not have and
    // does nothing, which is the right answer from a server that cannot rename oceans.
    public static final int OCEAN = 16;

    // In a rename only (1.38.0, #100): RIVER + k is river k of the continent i, j, in the order
    // AtlasNetwork.RiverNames lists them. An older server ignores it, as it does OCEAN.
    public static final int RIVER = 32;
    public static final int MAX_RIVERS = 64;

    public boolean sea() {
        return region == SEA;
    }

    public static long key(int i, int j, int region) {
        return ((long) i << 36) ^ ((long) (j & 0xFFFFFFF) << 4) ^ (region & 0xF);
    }

    public long key() {
        return key(i, j, region);
    }

    public RegionInfo withNames(String continent, String name, String continentFinder, String continentFinderId,
            String regionFinder, String regionFinderId) {
        return new RegionInfo(i, j, region, continent, name, stone, ores, plants, trees, monsters, creatures, preset,
                tier, kind, continentFinder, continentFinderId, regionFinder, regionFinderId, traits, hazards, boons,
                levelMin, levelMax, monsterCap, frontier);
    }

    void write(FriendlyByteBuf buf) {
        buf.writeVarInt(i);
        buf.writeVarInt(j);
        buf.writeVarInt(region);
        buf.writeUtf(continent);
        buf.writeUtf(name);
        buf.writeUtf(stone);
        writeEntries(buf, ores);
        writeEntries(buf, plants);
        writeEntries(buf, trees);
        writeEntries(buf, monsters);
        writeEntries(buf, creatures);
        buf.writeUtf(preset);
        buf.writeUtf(tier);
        buf.writeUtf(kind);
        buf.writeUtf(continentFinder);
        buf.writeUtf(continentFinderId);
        buf.writeUtf(regionFinder);
        buf.writeUtf(regionFinderId);
        buf.writeCollection(traits, FriendlyByteBuf::writeUtf);
        buf.writeCollection(hazards, FriendlyByteBuf::writeUtf);
        buf.writeCollection(boons, FriendlyByteBuf::writeUtf);
        buf.writeVarInt(levelMin + 1);
        buf.writeVarInt(levelMax + 1);
        buf.writeFloat(monsterCap);
        buf.writeUtf(frontier);
    }

    static RegionInfo read(FriendlyByteBuf buf) {
        return new RegionInfo(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readUtf(),
                buf.readUtf(), buf.readUtf(), readEntries(buf), readEntries(buf), readEntries(buf), readEntries(buf),
                readEntries(buf), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf(),
                buf.readUtf(), buf.readUtf(), strings(buf), strings(buf), strings(buf), buf.readVarInt() - 1,
                buf.readVarInt() - 1, buf.readFloat(), buf.readUtf());
    }

    private static List<String> strings(FriendlyByteBuf buf) {
        final int n = Math.min(buf.readVarInt(), 32);
        final List<String> out = new ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            out.add(buf.readUtf());
        }
        return List.copyOf(out);
    }

    private static void writeEntries(FriendlyByteBuf buf, List<Entry> entries) {
        buf.writeVarInt(entries.size());
        for (Entry e : entries) {
            buf.writeUtf(e.id);
            buf.writeBoolean(e.abundant);
        }
    }

    private static List<Entry> readEntries(FriendlyByteBuf buf) {
        final int n = Math.min(buf.readVarInt(), 64);
        final List<Entry> out = new ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            out.add(new Entry(buf.readUtf(), buf.readBoolean()));
        }
        return List.copyOf(out);
    }
}
