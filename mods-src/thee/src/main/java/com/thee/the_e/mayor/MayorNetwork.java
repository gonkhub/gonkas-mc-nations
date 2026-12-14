package com.thee.the_e.mayor;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// THE MAYOR PAGE'S WIRE (#121, ruled Q9: the switch lives in Minecolonies' Town Hall window, on a
// page of its own). The page asks for its colony's mayor by the Town Hall's position; the server
// answers with what the page shows. Switching and the budget come back the same way and are
// checked here exactly as the /mayor commands check them (Mayor.setPuppet, Mayor.setBudget): the
// colony's owner only.
//
// OPTIONAL CHANNEL, the rule for any new message while the held-back jar is developed: a client
// with this build can still join a server without it, and the other way round.
public final class MayorNetwork {

    private static final String VERSION = "1";

    private MayorNetwork() {
    }

    public record Ask(BlockPos hall) implements CustomPacketPayload {
        public static final Type<Ask> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "mayor_ask"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Ask> STREAM_CODEC = StreamCodec.of(
                (buf, ask) -> buf.writeBlockPos(ask.hall()), buf -> new Ask(buf.readBlockPos()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // `budget` < 0 leaves the budget as it is; `puppet` 0 off, 1 on, anything else unchanged.
    public record Set(BlockPos hall, int puppet, long budget) implements CustomPacketPayload {
        public static final Type<Set> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "mayor_set"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Set> STREAM_CODEC = StreamCodec.of(
                (buf, set) -> {
                    buf.writeBlockPos(set.hall());
                    buf.writeVarInt(set.puppet());
                    buf.writeVarLong(set.budget());
                },
                buf -> new Set(buf.readBlockPos(), buf.readVarInt(), buf.readVarLong()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // What the page shows. `unowned`: nobody owns the colony, so it always runs itself. `mine`:
    // the asking player owns it and may change it. `note` is the answer to the last change, or "".
    public record Status(BlockPos hall, boolean unowned, boolean mine, boolean on, long budget, long spent,
            String next, String note) implements CustomPacketPayload {
        public static final Type<Status> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "mayor_status"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Status> STREAM_CODEC = StreamCodec.of(
                (buf, status) -> {
                    buf.writeBlockPos(status.hall());
                    buf.writeBoolean(status.unowned());
                    buf.writeBoolean(status.mine());
                    buf.writeBoolean(status.on());
                    buf.writeVarLong(status.budget());
                    buf.writeVarLong(status.spent());
                    buf.writeUtf(status.next());
                    buf.writeUtf(status.note());
                },
                buf -> new Status(buf.readBlockPos(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                        buf.readVarLong(), buf.readVarLong(), buf.readUtf(), buf.readUtf()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register(final RegisterPayloadHandlersEvent event) {
        final net.neoforged.neoforge.network.registration.PayloadRegistrar registrar = event.registrar(VERSION).optional();
        registrar.playToServer(Ask.TYPE, Ask.STREAM_CODEC, MayorNetwork::handleAsk);
        registrar.playToServer(Set.TYPE, Set.STREAM_CODEC, MayorNetwork::handleSet);
        registrar.playToClient(Status.TYPE, Status.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> com.thee.the_e.client.ClientMayor.accept(payload)));
    }

    private static void handleAsk(final Ask payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && near(player, payload.hall())) {
                PacketDistributor.sendToPlayer(player, status(player.server, player, payload.hall(), ""));
            }
        });
    }

    private static void handleSet(final Set payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player) || !near(player, payload.hall())) {
                return;
            }
            final MinecraftServer server = player.server;
            final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(server, player.serverLevel().dimension(),
                    payload.hall());
            Mayor.Change change = Mayor.Change.OK;
            if (payload.puppet() == 0 || payload.puppet() == 1) {
                change = Mayor.setPuppet(server, player, ref, payload.puppet() == 1);
            }
            if (change == Mayor.Change.OK && payload.budget() >= 0L) {
                change = Mayor.setBudget(server, player, ref, payload.budget());
            }
            PacketDistributor.sendToPlayer(player, status(server, player, payload.hall(),
                    change == Mayor.Change.OK ? "" : Mayor.explain(change)));
        });
    }

    // The page is opened at the Town Hall; a request from across the world is not answered.
    private static boolean near(ServerPlayer player, BlockPos hall) {
        return player.blockPosition().distSqr(hall) <= 64.0D * 64.0D;
    }

    public static Status status(MinecraftServer server, ServerPlayer player, BlockPos hall, String note) {
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(server, player.serverLevel().dimension(), hall);
        final Settlement record = ref == null ? null : SettlementData.get(server).byId(SettlementData.idForColony(ref));
        if (ref == null || record == null) {
            return new Status(hall, false, false, false, 0L, 0L, "", "This colony is not on the books yet");
        }
        final long now = server.overworld().getGameTime();
        final MayorPlan.Census census = ColonyIntegration.mayorCensus(ref);
        final String next = census == null ? "" : MayorPlan.next(census, key -> record.mayor().isBlocked(key, now)).describe();
        return new Status(hall, ColonyIntegration.isUnowned(ref), player.getUUID().equals(ColonyIntegration.ownerOf(ref)),
                Mayor.runs(ref, record), Mayor.budget(record), record.mayor().spentOn(MayorBudget.day(server)), next, note);
    }
}
