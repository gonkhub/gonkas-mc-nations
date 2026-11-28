package com.thee.the_e.nation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// The three messages behind the nation territory layer.
//
//   Territories    server -> client   every nation's outline, for the Xaero layer to draw
//   OpenEditor     server -> client   `/nation border draw` succeeded: open the map, draw mode on
//   SetTerritory   client -> server   the founder finished drawing (empty points = clear)
//
// The client-bound handlers only touch com.thee.the_e.client.ClientTerritory (plain data, no
// client classes) and XaeroIntegration (guarded), so registering them on a dedicated server —
// which NeoForge requires for both directions — loads nothing client-only.
public final class TerritoryNetwork {
    private static final String VERSION = "1";

    private TerritoryNetwork() {
    }

    // ---- payloads -------------------------------------------------------------------

    public record Territories(List<TerritoryService.Outline> outlines) implements CustomPacketPayload {
        public static final Type<Territories> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "nation_territories"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Territories> STREAM_CODEC =
                StreamCodec.of(Territories::write, Territories::read);

        private static void write(RegistryFriendlyByteBuf buf, Territories payload) {
            buf.writeVarInt(payload.outlines.size());
            for (TerritoryService.Outline o : payload.outlines) {
                buf.writeUUID(o.nation());
                buf.writeUtf(o.name());
                buf.writeInt(o.colour());
                buf.writeUtf(o.dimension());
                buf.writeBoolean(o.drawn());
                buf.writeVarIntArray(o.points());
            }
        }

        private static Territories read(RegistryFriendlyByteBuf buf) {
            final int n = buf.readVarInt();
            final List<TerritoryService.Outline> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(new TerritoryService.Outline(buf.readUUID(), buf.readUtf(), buf.readInt(),
                        buf.readUtf(), buf.readBoolean(),
                        // Auto outlines are hull-sized; drawn ones are capped at MAX_POINTS.
                        buf.readVarIntArray(TerritoryService.MAX_POINTS * 64)));
            }
            return new Territories(out);
        }

        // Records compare arrays by identity, so "did anything change since the last send"
        // needs its own hash over the contents.
        public int contentHash() {
            int h = 1;
            for (TerritoryService.Outline o : outlines) {
                h = 31 * h + Objects.hash(o.nation(), o.name(), o.colour(), o.dimension(), o.drawn());
                h = 31 * h + Arrays.hashCode(o.points());
            }
            return h;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record OpenEditor(UUID nation, String name) implements CustomPacketPayload {
        public static final Type<OpenEditor> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "nation_border_editor"));

        public static final StreamCodec<RegistryFriendlyByteBuf, OpenEditor> STREAM_CODEC =
                StreamCodec.of((buf, p) -> {
                    buf.writeUUID(p.nation);
                    buf.writeUtf(p.name);
                }, buf -> new OpenEditor(buf.readUUID(), buf.readUtf()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SetTerritory(UUID nation, String dimension, int[] points) implements CustomPacketPayload {
        public static final Type<SetTerritory> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "nation_border_set"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SetTerritory> STREAM_CODEC =
                StreamCodec.of((buf, p) -> {
                    buf.writeUUID(p.nation);
                    buf.writeUtf(p.dimension);
                    buf.writeVarIntArray(p.points);
                }, buf -> new SetTerritory(buf.readUUID(), buf.readUtf(),
                        // Read-side cap a little above MAX_POINTS, so an oversized outline still
                        // decodes and is refused with a message rather than a disconnect.
                        buf.readVarIntArray(TerritoryService.MAX_POINTS * 4)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ---- registration ---------------------------------------------------------------

    public static void register(RegisterPayloadHandlersEvent event) {
        final var registrar = event.registrar(VERSION);
        registrar.playToClient(Territories.TYPE, Territories.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientTerritory.accept(payload.outlines())));
        registrar.playToClient(OpenEditor.TYPE, OpenEditor.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientTerritory.openEditor(
                                payload.nation(), payload.name())));
        registrar.playToServer(SetTerritory.TYPE, SetTerritory.STREAM_CODEC,
                TerritoryNetwork::handleSet);
    }

    // The founder's drawing arrives. Re-checks EVERYTHING the command checked when it opened
    // the editor — authority can change while a map is open, and the payload is a client's
    // word, not the server's.
    private static void handleSet(SetTerritory payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final SettlementData data = SettlementData.get(player.getServer());
            final Nation nation = data.nation(payload.nation());
            if (nation == null) {
                player.sendSystemMessage(Component.literal("That nation no longer exists"));
                return;
            }
            final boolean leads = player.hasPermissions(2)
                    || nation.founder().filter(id -> id.equals(player.getUUID())).isPresent();
            if (!leads) {
                player.sendSystemMessage(Component.literal(
                        "Only " + nation.name() + "'s founder can draw its territory"));
                return;
            }
            if (payload.points().length == 0) {
                nation.clearTerritory();
                TerritoryService.push(player.getServer());
                player.sendSystemMessage(Component.literal(nation.name()
                        + "'s territory is back to the automatic outline"));
                return;
            }
            final String problem = TerritoryService.validate(player.getServer(), data, nation,
                    payload.dimension(), payload.points());
            if (problem != null) {
                player.sendSystemMessage(Component.literal("Territory not saved: " + problem));
                return;
            }
            nation.setTerritory(payload.points(), payload.dimension());
            TerritoryService.push(player.getServer());
            theE.LOGGER.info("[{}] {} drew {}'s territory ({} points)", theE.MODID,
                    player.getName().getString(), nation.name(), payload.points().length / 2);
            player.sendSystemMessage(Component.literal(nation.name() + "'s territory is saved ("
                    + payload.points().length / 2 + " points)"));
        });
    }
}
