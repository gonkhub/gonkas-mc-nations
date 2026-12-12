package com.thee.the_e.sculk;

import java.util.ArrayList;
import java.util.List;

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

// THE WAYS THE SCULK HAS CUT, ON THE WORLD MAP (thee 1.70.0, gonkhub/gonkas-mc-nations#118).
//
// A road that stops carrying goods with no word of why is a bug report. So every way the Sculk
// has cut is sent to everybody's map, with the city that cut it: the map draws the dead link in
// the Sculk's colour and a line from it to the city. Roads, railways and lanes are things in the
// world anybody can walk up to, so, like the links themselves (TradeMapNetwork), everybody sees
// all of them.
//
// ITS OWN OPTIONAL CHANNEL, for the reason caravan.CounterNetwork gives: a client and a server
// one version apart must still connect, and the trade map's own payload cannot grow a field
// without breaking that.
//
// NOTHING IS SENT WHILE THE SCULK IS OFF - not an empty list every half minute, nothing - except
// one empty list after it is switched off with cuts still on people's maps.
public final class SculkMapNetwork {

    private static final String VERSION = "1";
    private static final long EVERY_TICKS = 600L;
    private static Cuts lastSent = new Cuts(List.of());

    private SculkMapNetwork() {
    }

    // One cut: the two colony centres, what kind of link it was (0 road, 1 rail, 2 water), and
    // the city to blame with its stage.
    public record CutLine(String dimension, int ax, int az, int bx, int bz, int mode, int cityX, int cityZ,
            int stage) {
    }

    public record Cuts(List<CutLine> cuts) implements CustomPacketPayload {
        public static final Type<Cuts> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "sculk_cuts"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Cuts> STREAM_CODEC = StreamCodec.of(
                (buf, cuts) -> {
                    buf.writeVarInt(cuts.cuts().size());
                    for (CutLine cut : cuts.cuts()) {
                        buf.writeUtf(cut.dimension());
                        buf.writeInt(cut.ax());
                        buf.writeInt(cut.az());
                        buf.writeInt(cut.bx());
                        buf.writeInt(cut.bz());
                        buf.writeVarInt(cut.mode());
                        buf.writeInt(cut.cityX());
                        buf.writeInt(cut.cityZ());
                        buf.writeVarInt(cut.stage());
                    }
                },
                buf -> {
                    final int count = buf.readVarInt();
                    final List<CutLine> cuts = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        cuts.add(new CutLine(buf.readUtf(), buf.readInt(), buf.readInt(), buf.readInt(),
                                buf.readInt(), buf.readVarInt(), buf.readInt(), buf.readInt(), buf.readVarInt()));
                    }
                    return new Cuts(cuts);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register(final RegisterPayloadHandlersEvent event) {
        event.registrar(VERSION).optional().playToClient(Cuts.TYPE, Cuts.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientSculkMap.accept(payload.cuts())));
    }

    // What a map would be sent now. Public for the scenario that checks it.
    public static Cuts current(MinecraftServer server) {
        final List<CutLine> out = new ArrayList<>();
        for (SculkRoutes.Cut cut : SculkRoutes.cuts(server, SettlementData.get(server))) {
            out.add(new CutLine(cut.a().dimension().location().toString(), cut.a().center().getX(),
                    cut.a().center().getZ(), cut.b().center().getX(), cut.b().center().getZ(), cut.mode(),
                    cut.city().pos().getX(), cut.city().pos().getZ(), SculkService.stage(cut.city())));
        }
        return new Cuts(out);
    }

    // Server tick. Every half minute with somebody online, and only while there is something to
    // say or something to take back.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % EVERY_TICKS != 0L || server.getPlayerList().getPlayerCount() == 0) {
            return;
        }
        if (!SculkSwitch.enabled() && lastSent.cuts().isEmpty()) {
            return;
        }
        lastSent = current(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.connection.hasChannel(Cuts.TYPE)) {
                PacketDistributor.sendToPlayer(player, lastSent);
            }
        }
    }
}
