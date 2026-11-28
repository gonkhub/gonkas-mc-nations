package com.gonkhub.track_planner;

import io.netty.buffer.ByteBuf;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Client to server: "plan signals along the existing track between these two points I clicked on the world map",
 * in the direction trains run (first to second point). See ExistingSignals.
 */
public record MapSignalRequest(int sx, int sz, int gx, int gz) implements CustomPacketPayload {
    public static final Type<MapSignalRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TrackPlanner.MOD_ID, "map_signals"));
    public static final StreamCodec<ByteBuf, MapSignalRequest> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, MapSignalRequest::sx, ByteBufCodecs.VAR_INT, MapSignalRequest::sz,
            ByteBufCodecs.VAR_INT, MapSignalRequest::gx, ByteBufCodecs.VAR_INT, MapSignalRequest::gz, MapSignalRequest::new);

    static final long COOLDOWN_MS = 2_000;
    static final Map<UUID, Long> last = new HashMap<>();

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }

    /** Runs on the server thread: it reads Create's track graph, which lives there. */
    public static void handle(MapSignalRequest r, IPayloadContext ctx) {
        if (!(ctx.player() instanceof ServerPlayer player)) return;
        ServerLevel level = player.serverLevel();
        if (level.dimension() != Level.OVERWORLD) return;
        long now = System.currentTimeMillis();
        if (now - last.getOrDefault(player.getUUID(), 0L) < COOLDOWN_MS) return;
        last.put(player.getUUID(), now);
        if (Math.hypot(r.gx - r.sx, r.gz - r.sz) > MapPlanRequest.MAX_DISTANCE) {
            player.sendSystemMessage(Component.literal("Track Planner: that's too far for one go; the limit is " + MapPlanRequest.MAX_DISTANCE + " blocks.").withStyle(ChatFormatting.RED));
            return;
        }
        LineEnd a = LineEnd.column(level, r.sx, r.sz), b = LineEnd.column(level, r.gx, r.gz);
        TrackPlanner.signalsAlong(level, a.pos(), b.pos(), player.getName().getString(), player.getUUID(), player::sendSystemMessage);
    }
}
