package com.thee.the_e.proto.postcard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.thee.the_e.proto.Prototypes;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

// PROTOTYPE - POSTCARDS (gonkhub/gonkas-mc-nations#140). Switched by
// data/thee/prototypes/postcards.json; see proto/Prototypes.
//
//   /postcard write <message>   one sheet of the paper in your hand becomes a postcard, stamped
//                               with the biome, how far out it was written and the day
//   /postcard send <player>     posts the postcard in your hand. It takes longer the farther it
//                               has to go (blocks_per_day), and reaches someone offline when
//                               they next log in. Uncollected after return_after_days, it goes
//                               back to its writer
//   /postcard                   what is in the post to and from you
//
// Goods move slowly in this world; a letter is the gentlest good there is. Distance is the
// only dial, so a card from 40,000 blocks out says so on its face.
//
// A postcard is PLAIN PAPER with a name, lore and custom data: no item, no registry entry, no
// packet. A client without this build sees the same card, and turning the prototype off leaves
// any cards already written as named paper.
public final class Postcards {
    private Postcards() {
    }

    public static final String NAME = "postcards";
    static final String TAG = "thee_postcard";
    private static final int MAX_MESSAGE = 180;
    private static final int WRAP = 32;
    private static final long TICKS_PER_DAY = 24_000L;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(Postcards::register);
        NeoForge.EVENT_BUS.addListener(Postcards::tick);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                PostcardData.get(player.server).seen(player.getUUID(), where(player));
            }
        });
    }

    // ---- the card ---------------------------------------------------------------------------

    public static boolean isCard(ItemStack stack) {
        return stack.is(Items.PAPER) && data(stack) != null;
    }

    static CompoundTag data(ItemStack stack) {
        final CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return null;
        }
        final CompoundTag tag = custom.copyTag();
        return tag.contains(TAG) ? tag.getCompound(TAG) : null;
    }

    public static boolean posted(ItemStack stack) {
        final CompoundTag d = data(stack);
        return d != null && d.getBoolean("posted");
    }

    // A written, unposted card. `place` is the biome's name.
    public static ItemStack write(String fromName, UUID from, String message, Component place, int x, int z,
            boolean overworld, long day) {
        final String msg = message.length() > MAX_MESSAGE ? message.substring(0, MAX_MESSAGE) : message;
        final ItemStack card = new ItemStack(Items.PAPER);
        final CompoundTag d = new CompoundTag();
        d.putUUID("from", from);
        d.putString("fromName", fromName);
        d.putString("message", msg);
        d.putInt("x", x);
        d.putInt("z", z);
        d.putBoolean("overworld", overworld);
        d.putLong("day", day);
        final CompoundTag root = new CompoundTag();
        root.put(TAG, d);
        card.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        card.set(DataComponents.CUSTOM_NAME, plain(Component.literal("Postcard from " + fromName)
                .withStyle(ChatFormatting.GOLD)));
        final List<Component> lore = new ArrayList<>();
        for (String line : wrap(msg)) {
            lore.add(plain(Component.literal(line).withStyle(ChatFormatting.WHITE)));
        }
        lore.add(plain(Component.literal("Written in ").append(place)
                .append(overworld ? ", " + String.format("%,d", out(x, z)) + " blocks out" : "")
                .withStyle(ChatFormatting.GRAY)));
        lore.add(plain(Component.literal("Day " + day).withStyle(ChatFormatting.DARK_GRAY)));
        card.set(DataComponents.LORE, new ItemLore(lore));
        return card;
    }

    // The same card, stamped as posted to `toName`.
    static ItemStack stamp(ItemStack card, String toName, long day) {
        final ItemStack out = card.copyWithCount(1);
        final CompoundTag root = out.get(DataComponents.CUSTOM_DATA).copyTag();
        root.getCompound(TAG).putBoolean("posted", true);
        root.getCompound(TAG).putString("to", toName);
        out.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        return withLine(out, Component.literal("Posted to " + toName + " on day " + day)
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    static ItemStack withLine(ItemStack card, Component line) {
        final ItemLore lore = card.getOrDefault(DataComponents.LORE, ItemLore.EMPTY);
        final List<Component> lines = new ArrayList<>(lore.lines());
        lines.add(plain(line));
        card.set(DataComponents.LORE, new ItemLore(lines));
        return card;
    }

    private static Component plain(Component c) {
        return c.copy().withStyle(Style.EMPTY.withItalic(false).applyTo(c.getStyle()));
    }

    static List<String> wrap(String text) {
        final List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > WRAP) {
                out.add(line.toString());
                line = new StringBuilder();
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(word);
        }
        if (line.length() > 0) {
            out.add(line.toString());
        }
        return out;
    }

    private static int out(int x, int z) {
        return (int) Math.round(Math.sqrt((double) x * x + (double) z * z));
    }

    // ---- the post ---------------------------------------------------------------------------

    // How far a card goes between two places: the post runs out from the middle of the world, so
    // it is as far as the farther end is from the middle. NOT the straight line between them: that
    // was the first cut, and its travel time put the recipient on a map for anyone with three
    // sheets of paper (#140 review). This gives away only how far out they are, to the nearest few
    // hundred blocks, which the reach standings already say. Across dimensions, a long way.
    public static int distance(PostcardData.Seen a, PostcardData.Seen b) {
        if (!a.overworld() || !b.overworld()) {
            return (int) Prototypes.number(NAME, "cross_dimension_blocks", 5000);
        }
        return Math.max(out(a.x(), a.z()), out(b.x(), b.z()));
    }

    // Ticks a card takes over `blocks`.
    public static long travel(int blocks) {
        final double perDay = Math.max(1, Prototypes.number(NAME, "blocks_per_day", 8000));
        final long min = (long) (Prototypes.number(NAME, "min_seconds", 60) * 20);
        final long max = (long) (Prototypes.number(NAME, "max_days", 2) * TICKS_PER_DAY);
        return Math.max(min, Math.min(max, Math.round(blocks / perDay * TICKS_PER_DAY)));
    }

    static PostcardData.Seen where(ServerPlayer player) {
        return new PostcardData.Seen(player.getBlockX(), player.getBlockZ(), player.level().dimension() == Level.OVERWORLD,
                player.getGameProfile().getName());
    }

    private static long day(MinecraftServer server) {
        return server.overworld().getDayTime() / TICKS_PER_DAY + 1;
    }

    private static void tick(ServerTickEvent.Post event) {
        final MinecraftServer server = event.getServer();
        if (server.overworld().getGameTime() % 100L != 0L || !Prototypes.on(NAME)) {
            return;
        }
        final PostcardData data = PostcardData.get(server);
        final long now = server.overworld().getGameTime();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            data.seen(player.getUUID(), where(player));
            for (PostcardData.Pending p : data.collect(player.getUUID(), now)) {
                deliver(server, player, p);
            }
        }
        final long expiry = (long) (Prototypes.number(NAME, "return_after_days", 14) * TICKS_PER_DAY);
        for (PostcardData.Pending p : data.expired(now, expiry)) {
            final PostcardData.Pending back = returned(p, now);
            if (back != null) {
                data.post(back);
            }
        }
    }

    // A card nobody collected, on its way back to whoever wrote it; null when it has already been
    // back once, or nobody knows who wrote it. Then it is gone.
    public static PostcardData.Pending returned(PostcardData.Pending p, long now) {
        final CompoundTag d = data(p.card());
        if (d == null || d.getBoolean("returned") || !d.hasUUID("from")) {
            return null;
        }
        final ItemStack card = p.card().copy();
        final CompoundTag root = card.get(DataComponents.CUSTOM_DATA).copyTag();
        root.getCompound(TAG).putBoolean("returned", true);
        card.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        withLine(card, Component.literal("Returned: " + p.toName() + " never collected it")
                .withStyle(ChatFormatting.DARK_GRAY));
        return new PostcardData.Pending(d.getUUID("from"), d.getString("fromName"), "the post office", card, now,
                p.blocks());
    }

    static void deliver(MinecraftServer server, ServerPlayer player, PostcardData.Pending p) {
        final ItemStack card = withLine(p.card().copy(), Component.literal("Arrived on day " + day(server) + ", "
                + "carried " + String.format("%,d", p.blocks()) + " blocks")
                .withStyle(ChatFormatting.DARK_GRAY));
        if (!player.getInventory().add(card)) {
            player.drop(card, false);
        }
        player.sendSystemMessage(Component.literal("A postcard from " + p.fromName() + " has arrived")
                .withStyle(ChatFormatting.GOLD)
                .append(Component.literal(p.blocks() >= 1000 ? ", carried " + String.format("%,d", p.blocks())
                        + " blocks." : ".").withStyle(ChatFormatting.GRAY)));
        player.playNotifySound(SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 1f, 1f);
    }

    // ---- commands ---------------------------------------------------------------------------

    private static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("postcard")
                .executes(Postcards::status)
                .then(Commands.literal("write")
                        .then(Commands.argument("message", StringArgumentType.greedyString())
                                .executes(Postcards::write)))
                .then(Commands.literal("send")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                        c.getSource().getServer().getPlayerNames(), b))
                                .executes(Postcards::send))));
    }

    private static boolean off(CommandSourceStack source) {
        if (Prototypes.on(NAME)) {
            return false;
        }
        source.sendFailure(Component.literal("Postcards are switched off on this server."));
        return true;
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        if (off(source)) {
            return 0;
        }
        final ServerPlayer player = source.getPlayer();
        final List<PostcardData.Pending> all = PostcardData.get(source.getServer()).all();
        final long toMe = player == null ? 0 : all.stream().filter(p -> p.to().equals(player.getUUID())).count();
        final long fromMe = player == null ? 0 : all.stream()
                .filter(p -> p.fromName().equals(player.getGameProfile().getName())).count();
        source.sendSuccess(() -> Component.literal("Postcards: hold paper and /postcard write <message>, then "
                + "/postcard send <player>. The farther it goes, the longer it takes.").withStyle(ChatFormatting.GRAY),
                false);
        source.sendSuccess(() -> Component.literal("In the post: " + toMe + " to you, " + fromMe + " from you.")
                .withStyle(ChatFormatting.GOLD), false);
        return (int) toMe;
    }

    private static int write(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        if (off(source)) {
            return 0;
        }
        final ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Only a player can write a postcard."));
            return 0;
        }
        final ItemStack hand = player.getMainHandItem();
        if (!hand.is(Items.PAPER) || isCard(hand) || hand.has(DataComponents.CUSTOM_NAME)) {
            source.sendFailure(Component.literal("Hold a plain sheet of paper to write on."));
            return 0;
        }
        final String message = StringArgumentType.getString(context, "message").trim();
        final ServerLevel level = player.serverLevel();
        final BlockPos pos = player.blockPosition();
        final Component place = level.getBiome(pos).unwrapKey()
                .<Component>map(k -> Component.translatable(k.location().toLanguageKey("biome")))
                .orElse(Component.literal("the wild"));
        final ItemStack card = write(player.getGameProfile().getName(), player.getUUID(), message, place,
                pos.getX(), pos.getZ(), level.dimension() == Level.OVERWORLD, day(source.getServer()));
        hand.shrink(1);
        if (!player.getInventory().add(card)) {
            player.drop(card, false);
        }
        source.sendSuccess(() -> Component.literal("Written. Hold it and /postcard send <player> to post it.")
                .withStyle(ChatFormatting.GOLD), false);
        return 1;
    }

    private static int send(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        if (off(source)) {
            return 0;
        }
        final ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Only a player can post a postcard."));
            return 0;
        }
        final ItemStack hand = player.getMainHandItem();
        if (!isCard(hand) || posted(hand)) {
            source.sendFailure(Component.literal(isCard(hand) ? "That card has already been through the post."
                    : "Hold a postcard to post it. /postcard write <message> makes one from paper."));
            return 0;
        }
        final MinecraftServer server = source.getServer();
        final String name = StringArgumentType.getString(context, "player");
        final ServerPlayer online = server.getPlayerList().getPlayerByName(name);
        final PostcardData data = PostcardData.get(server);
        final UUID to = online != null ? online.getUUID() : data.named(name);
        final PostcardData.Seen there = online != null ? where(online) : to == null ? null : data.seen(to);
        if (to == null || there == null) {
            source.sendFailure(Component.literal("The post does not know anyone called " + name
                    + ". It knows everyone who has been on since postcards began."));
            return 0;
        }
        final String toName = there.name();
        final int blocks = distance(where(player), there);
        final long ticks = travel(blocks);
        final ItemStack card = stamp(hand, toName, day(server));
        hand.shrink(1);
        data.post(new PostcardData.Pending(to, toName, player.getGameProfile().getName(), card,
                server.overworld().getGameTime() + ticks, blocks));
        final long minutes = Math.max(1, Math.round(ticks / 1200.0));
        source.sendSuccess(() -> Component.literal("Posted to " + toName + ". ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("It should arrive in about " + minutes
                        + (minutes == 1 ? " minute." : " minutes.")).withStyle(ChatFormatting.GRAY)), false);
        return 1;
    }
}
