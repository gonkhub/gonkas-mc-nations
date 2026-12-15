package com.thee.the_e.festival;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

// FAIRS ON THE WORLD MAP (thee 1.73.0, gonkhub/gonkas-mc-nations#133).
//
// A colony holding a fair is marked on everyone's map, at the trade map's own node for it (its
// centre), so the client can put the two together the way it does frontier camps.
//
// ITS OWN OPTIONAL CHANNEL, for the reason outpost.FrontierCampNetwork gives: a client and a
// server one version apart must still connect, and no existing payload can grow a field without
// breaking that. A client without it simply shows no mark.
//
// Sent every half minute while there is a fair, at once when one starts or ends, and one empty
// list after the last one is over.
public final class FestivalNetwork {

    private static final String VERSION = "1";
    private static final long EVERY_TICKS = 600L;
    private static Fairs lastSent = new Fairs(List.of());

    private FestivalNetwork() {
    }

    // One fair: where the colony's map node stands, its name, and game ticks until it is over.
    public record Fair(String dimension, int x, int z, String name, long ticksLeft) {
        // What the map writes beside it.
        public String label() {
            return "Fair today \u2014 the counter pays more";
        }
    }

    public record Fairs(List<Fair> fairs) implements CustomPacketPayload {
        public static final Type<Fairs> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "festivals"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Fairs> STREAM_CODEC = StreamCodec.of(
                (buf, fairs) -> {
                    buf.writeVarInt(fairs.fairs().size());
                    for (Fair fair : fairs.fairs()) {
                        buf.writeUtf(fair.dimension());
                        buf.writeInt(fair.x());
                        buf.writeInt(fair.z());
                        buf.writeUtf(fair.name());
                        buf.writeVarLong(fair.ticksLeft());
                    }
                },
                buf -> {
                    final int count = buf.readVarInt();
                    final List<Fair> fairs = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        fairs.add(new Fair(buf.readUtf(), buf.readInt(), buf.readInt(), buf.readUtf(),
                                buf.readVarLong()));
                    }
                    return new Fairs(fairs);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register(final RegisterPayloadHandlersEvent event) {
        // What was last sent belongs to one server's run: on a single-player world it would
        // otherwise carry into the next world opened in the same game.
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                (net.neoforged.neoforge.event.server.ServerStoppedEvent stopped) -> lastSent = new Fairs(List.of()));
        event.registrar(VERSION).optional().playToClient(Fairs.TYPE, Fairs.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientFestivals.accept(payload.fairs())));
    }

    // What a map would be sent now: every fair being held. Public for the scenario.
    public static Fairs current(MinecraftServer server) {
        if (!Festivals.enabled()) {
            return new Fairs(List.of());
        }
        final long now = server.overworld().getGameTime();
        final SettlementData data = SettlementData.get(server);
        final List<Fair> out = new ArrayList<>();
        for (Map.Entry<UUID, FestivalData.Fair> entry : FestivalData.get(server).fairs().entrySet()) {
            final Settlement colony = data.byId(entry.getKey());
            if (colony == null || entry.getValue().ends() <= now) {
                continue;
            }
            out.add(new Fair(colony.dimension().location().toString(), colony.center().getX(),
                    colony.center().getZ(), colony.name(), entry.getValue().ends() - now));
        }
        return new Fairs(out);
    }

    // Server tick. Every half minute with somebody online, while there is a fair or one to take
    // off the map.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % EVERY_TICKS != 0L) {
            return;
        }
        send(server, false);
    }

    // At once: a fair started or ended.
    public static void broadcast(MinecraftServer server) {
        send(server, true);
    }

    private static void send(MinecraftServer server, boolean force) {
        if (server.getPlayerList().getPlayerCount() == 0) {
            return;
        }
        final Fairs now = current(server);
        if (now.fairs().isEmpty() && lastSent.fairs().isEmpty() && !force) {
            return;
        }
        lastSent = now;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.connection.hasChannel(Fairs.TYPE)) {
                PacketDistributor.sendToPlayer(player, now);
            }
        }
    }
}
