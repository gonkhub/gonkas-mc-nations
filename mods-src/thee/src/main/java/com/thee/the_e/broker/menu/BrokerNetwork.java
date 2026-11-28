package com.thee.the_e.broker.menu;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// Client-to-server message for the Mechanical Broker's configuration dialogue.
//
// ONE PAYLOAD, AND ONLY BECAUSE THE VALUE IS ABSOLUTE. The mode toggle still rides vanilla's
// menu-button channel (BrokerMenu.clickMenuButton), which is the right tool for a control
// that carries no value. The buy target stopped being that the moment it became a Create
// ScrollInput: a scroll wheel reports "the number is now 384", not "add 64", and encoding an
// arbitrary integer into a button id would be a clever trick that breaks the first time the
// vault's capacity outgrows the space it was squeezed into.
//
// NOTHING HERE TRUSTS THE CLIENT, same rule MarketNetwork states. The amount is re-clamped
// server-side against the vault's real capacity for the good actually filtered
// (MechanicalBrokerBlockEntity.setBuyTarget), and the position is only accepted if the player
// genuinely has THAT Broker's menu open — so this cannot be used to reconfigure a block
// across the map, or one the player never opened.
public final class BrokerNetwork {
    private static final String VERSION = "1";

    private BrokerNetwork() {
    }

    public record SetBuyTarget(BlockPos pos, int amount) implements CustomPacketPayload {
        public static final Type<SetBuyTarget> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "broker_buy_target"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SetBuyTarget> STREAM_CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC, SetBuyTarget::pos,
                        ByteBufCodecs.VAR_INT, SetBuyTarget::amount,
                        SetBuyTarget::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar(VERSION).playToServer(SetBuyTarget.TYPE, SetBuyTarget.STREAM_CODEC,
                BrokerNetwork::handleBuyTarget);
    }

    private static void handleBuyTarget(SetBuyTarget payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            // The open menu IS the permission check: it was opened by right-clicking the block
            // in reach, and AbstractContainerMenu.stillValid keeps checking that the player has
            // not walked away.
            if (!(player.containerMenu instanceof BrokerMenu menu) || !menu.pos().equals(payload.pos())) {
                return;
            }
            if (player.level().getBlockEntity(payload.pos()) instanceof MechanicalBrokerBlockEntity broker) {
                broker.setBuyTarget(payload.amount());
            }
        });
    }
}
