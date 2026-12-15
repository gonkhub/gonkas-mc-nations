package com.thee.the_e.outpost;

import java.util.ArrayList;
import java.util.List;

import com.thee.the_e.theE;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

// FRONTIER CAMPS ON THE WORLD MAP (thee 1.73.0, gonkhub/gonkas-mc-nations#130).
//
// A camp is a waypoint for everyone exploring past it, so everyone's map marks it, with how far
// out it is: "Frontier camp - 34,200 blocks out". The outpost itself is already on the map as a
// trading place (TradeMapNetwork.Node); this says which of those are camps.
//
// ITS OWN OPTIONAL CHANNEL, for the reason caravan.CounterNetwork gives: a client and a server
// one version apart must still connect, and the trade map's own payload cannot grow a field
// without breaking that. A client without it simply shows a camp as any other outpost.
//
// Nothing is sent while there are no camps, except one empty list after the last one goes.
public final class FrontierCampNetwork {

    private static final String VERSION = "1";
    private static final long EVERY_TICKS = 600L;
    private static Camps lastSent = new Camps(List.of());

    private FrontierCampNetwork() {
    }

    // One camp: where its block stands, whose it is, and whole blocks from x=0, z=0.
    public record Camp(String dimension, int x, int z, String name, int distance) {
        // What the map writes beside it.
        public String label() {
            return "Frontier camp \u2014 " + Outposts.campDistance(distance)
                    + " blocks out";
        }
    }

    public record Camps(List<Camp> camps) implements CustomPacketPayload {
        public static final Type<Camps> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "frontier_camps"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Camps> STREAM_CODEC = StreamCodec.of(
                (buf, camps) -> {
                    buf.writeVarInt(camps.camps().size());
                    for (Camp camp : camps.camps()) {
                        buf.writeUtf(camp.dimension());
                        buf.writeInt(camp.x());
                        buf.writeInt(camp.z());
                        buf.writeUtf(camp.name());
                        buf.writeVarInt(camp.distance());
                    }
                },
                buf -> {
                    final int count = buf.readVarInt();
                    final List<Camp> camps = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        camps.add(new Camp(buf.readUtf(), buf.readInt(), buf.readInt(), buf.readUtf(),
                                buf.readVarInt()));
                    }
                    return new Camps(camps);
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
                (net.neoforged.neoforge.event.server.ServerStoppedEvent stopped) -> lastSent = new Camps(List.of()));
        event.registrar(VERSION).optional().playToClient(Camps.TYPE, Camps.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientFrontierCamps.accept(payload.camps())));
    }

    // What a map would be sent now: every camp, everybody's. Public for the scenario.
    public static Camps current(MinecraftServer server) {
        final com.thee.the_e.settlement.SettlementData settlements =
                com.thee.the_e.settlement.SettlementData.get(server);
        final List<Camp> out = new ArrayList<>();
        for (Outpost outpost : OutpostData.get(server).all()) {
            if (!Outposts.camp(outpost)) {
                continue;
            }
            // The name the trade map gives its node, so the client can put the two together.
            final com.thee.the_e.settlement.Settlement settlement = settlements.byId(outpost.id());
            out.add(new Camp(outpost.dimension().location().toString(), outpost.pos().getX(), outpost.pos().getZ(),
                    settlement == null ? outpost.ownerName() + "'s outpost" : settlement.name(),
                    Outposts.distanceOut(outpost.pos())));
        }
        return new Camps(out);
    }

    // Server tick. Every half minute with somebody online, while there is a camp or one to take
    // off the map.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % EVERY_TICKS != 0L || server.getPlayerList().getPlayerCount() == 0) {
            return;
        }
        final Camps now = current(server);
        if (now.camps().isEmpty() && lastSent.camps().isEmpty()) {
            return;
        }
        lastSent = now;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.connection.hasChannel(Camps.TYPE)) {
                PacketDistributor.sendToPlayer(player, now);
            }
        }
    }
}
