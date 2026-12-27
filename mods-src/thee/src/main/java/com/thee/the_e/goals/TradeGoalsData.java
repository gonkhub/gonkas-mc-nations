package com.thee.the_e.goals;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// Which trade goals each player has earned (#150), so one earned while they were away is given when
// they come back.
public final class TradeGoalsData extends SavedData {
    public static final String ID = "thee_trade_goals";

    private final Map<UUID, Set<String>> earned = new HashMap<>();

    public static TradeGoalsData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(TradeGoalsData::new, TradeGoalsData::load, null), ID);
    }

    // True the first time only.
    public boolean add(UUID player, String goal) {
        if (!earned.computeIfAbsent(player, id -> new LinkedHashSet<>()).add(goal)) {
            return false;
        }
        setDirty();
        return true;
    }

    public List<String> of(UUID player) {
        return List.copyOf(earned.getOrDefault(player, Set.of()));
    }

    // For tests, whose players are nobody.
    public void forget(UUID player) {
        if (earned.remove(player) != null) {
            setDirty();
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final CompoundTag players = new CompoundTag();
        earned.forEach((player, goals) -> {
            final ListTag list = new ListTag();
            goals.forEach(goal -> list.add(StringTag.valueOf(goal)));
            players.put(player.toString(), list);
        });
        tag.put("players", players);
        return tag;
    }

    public static TradeGoalsData load(CompoundTag tag, HolderLookup.Provider registries) {
        final TradeGoalsData data = new TradeGoalsData();
        final CompoundTag players = tag.getCompound("players");
        for (String player : players.getAllKeys()) {
            final Set<String> goals = new LinkedHashSet<>();
            for (Tag goal : players.getList(player, Tag.TAG_STRING)) {
                goals.add(goal.getAsString());
            }
            data.earned.put(UUID.fromString(player), goals);
        }
        return data;
    }
}
