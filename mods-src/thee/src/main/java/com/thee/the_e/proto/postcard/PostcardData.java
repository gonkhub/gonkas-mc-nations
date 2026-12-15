package com.thee.the_e.proto.postcard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;

// Postcards in the post (gonkhub/gonkas-mc-nations#140), and where each player was last seen,
// which is where a card to someone offline is carried to.
public final class PostcardData extends SavedData {
    public static final String ID = "thee_postcards";

    // A card on its way to `to`, there at game time `due`, carried `blocks`.
    public record Pending(UUID to, String toName, String fromName, ItemStack card, long due, int blocks) {
        CompoundTag save(HolderLookup.Provider registries) {
            final CompoundTag tag = new CompoundTag();
            tag.putUUID("to", to);
            tag.putString("toName", toName);
            tag.putString("fromName", fromName);
            tag.put("card", card.save(registries));
            tag.putLong("due", due);
            tag.putInt("blocks", blocks);
            return tag;
        }

        static Pending load(CompoundTag tag, HolderLookup.Provider registries) {
            return new Pending(tag.getUUID("to"), tag.getString("toName"), tag.getString("fromName"),
                    ItemStack.parse(registries, tag.getCompound("card")).orElse(ItemStack.EMPTY), tag.getLong("due"),
                    tag.getInt("blocks"));
        }
    }

    // Where a player was last seen: x, z, overworld or not.
    public record Seen(int x, int z, boolean overworld) {
    }

    private final List<Pending> post = new ArrayList<>();
    private final Map<UUID, Seen> seen = new HashMap<>();

    public PostcardData() {
    }

    public static PostcardData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(PostcardData::new, PostcardData::load, null), ID);
    }

    public void post(Pending card) {
        post.add(card);
        setDirty();
    }

    public List<Pending> all() {
        return List.copyOf(post);
    }

    // Takes out and returns every card for `to` that is due by `now`.
    public List<Pending> collect(UUID to, long now) {
        final List<Pending> out = new ArrayList<>();
        post.removeIf(p -> {
            if (p.to().equals(to) && p.due() <= now) {
                out.add(p);
                return true;
            }
            return false;
        });
        if (!out.isEmpty()) {
            setDirty();
        }
        return out;
    }

    public void seen(UUID player, Seen where) {
        if (!where.equals(seen.put(player, where))) {
            setDirty();
        }
    }

    public Seen seen(UUID player) {
        return seen.get(player);
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final ListTag cards = new ListTag();
        post.forEach(p -> cards.add(p.save(registries)));
        tag.put("post", cards);
        final ListTag where = new ListTag();
        seen.forEach((id, s) -> {
            final CompoundTag t = new CompoundTag();
            t.putUUID("id", id);
            t.putInt("x", s.x());
            t.putInt("z", s.z());
            t.putBoolean("overworld", s.overworld());
            where.add(t);
        });
        tag.put("seen", where);
        return tag;
    }

    public static PostcardData load(CompoundTag tag, HolderLookup.Provider registries) {
        final PostcardData data = new PostcardData();
        for (Tag t : tag.getList("post", Tag.TAG_COMPOUND)) {
            final Pending p = Pending.load((CompoundTag) t, registries);
            if (!p.card().isEmpty()) {
                data.post.add(p);
            }
        }
        for (Tag t : tag.getList("seen", Tag.TAG_COMPOUND)) {
            final CompoundTag c = (CompoundTag) t;
            data.seen.put(c.getUUID("id"), new Seen(c.getInt("x"), c.getInt("z"), c.getBoolean("overworld")));
        }
        return data;
    }
}
