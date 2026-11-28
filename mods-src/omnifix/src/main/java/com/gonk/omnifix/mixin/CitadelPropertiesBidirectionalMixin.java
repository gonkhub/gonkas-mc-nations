package com.gonk.omnifix.mixin;

import com.github.alexthe666.citadel.Citadel;
import com.github.alexthe666.citadel.server.message.PropertiesMessage;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Stops the Alex's Caves Spelunkery Table and Cave Codex from kicking the player off the server.
 *
 * Citadel's {@code citadel:properties} payload ({@link PropertiesMessage}) carries a player's
 * "Citadel tag", the NBT blob Alex's Caves keeps Cave Book research in. It is meant to travel both
 * ways: its {@code handle} method has a clientbound branch that hands the tag to
 * {@code Citadel.PROXY.handlePropertiesPacket}, and Alex's Caves'
 * {@code CaveBookProgress.saveCaveBookProgress} sends it from the server with
 * {@code PacketDistributor.sendToPlayersTrackingEntityAndSelf} every time research is unlocked.
 * That happens when a Spelunkery Table translation finishes and again when a Cave Codex is read.
 *
 * But Citadel 2.7.6 registers it with {@code registrar.playToServer(...)}. On NeoForge 1.21.1 a
 * payload registered server-bound only has no clientbound codec, so the server's custom_payload
 * encoder falls through to the {@code DiscardedPayload} codec, which throws a ClassCastException
 * on a PropertiesMessage. Netty turns that into
 * {@code EncoderException: Failed to encode packet 'clientbound/minecraft:custom_payload'} and
 * drops the connection, for the player AND anyone tracking them, since the same send goes to
 * every tracker. Observed on the nations server 2026-11-24: the "Lorem Ipsum" advancement (first
 * translation) and the disconnect landed in the same second. The research itself is already saved
 * server-side by then (setCitadelTag runs before the send), so nothing is lost but the session.
 *
 * The fix registers that one payload with {@code playBidirectional} instead, the same handler and
 * codec Citadel already passes. Client-to-server traffic (the Patreon/cape config screens) is
 * unchanged; server-to-client now encodes, and lands in the client branch Citadel already wrote.
 * Anything else Citadel registers through playToServer passes straight through.
 *
 * Both ends need this: payload direction is part of each side's own registry, so a client
 * without it would refuse to decode the packet the server can now send. It is a common mixin,
 * and the pack ships omnifix on both sides.
 *
 * Patching Alex's Caves to stop sending was considered and rejected: the client then never sees
 * its own research, so the Cave Book stays locked until relog.
 */
@Mixin(value = Citadel.class, remap = false)
public abstract class CitadelPropertiesBidirectionalMixin {
   @Redirect(
      method = "registerPayloads",
      at = @At(
         value = "INVOKE",
         target = "Lnet/neoforged/neoforge/network/registration/PayloadRegistrar;playToServer(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;Lnet/minecraft/network/codec/StreamCodec;Lnet/neoforged/neoforge/network/handling/IPayloadHandler;)Lnet/neoforged/neoforge/network/registration/PayloadRegistrar;"
      ),
      require = 1
   )
   private static <T extends CustomPacketPayload> PayloadRegistrar omnifix$propertiesBothWays(
      PayloadRegistrar registrar,
      CustomPacketPayload.Type<T> type,
      StreamCodec<? super RegistryFriendlyByteBuf, T> codec,
      IPayloadHandler<T> handler
   ) {
      if (type == PropertiesMessage.TYPE) {
         return registrar.playBidirectional(type, codec, handler);
      }
      return registrar.playToServer(type, codec, handler);
   }
}
