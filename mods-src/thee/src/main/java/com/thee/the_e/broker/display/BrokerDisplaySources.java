package com.thee.the_e.broker.display;

import org.jetbrains.annotations.Nullable;

import com.simibubi.create.api.behaviour.display.DisplaySource;
import com.simibubi.create.api.registry.CreateRegistries;
import com.simibubi.create.content.redstone.displayLink.DisplayLinkContext;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;
import com.thee.the_e.broker.MechanicalBrokers;
import com.thee.the_e.theE;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

// Everything a Display Link can read off a Mechanical Broker.
//
// TWO SEPARATE STEPS, and missing either one leaves the feature half-built in a way that is
// easy to mistake for the other. A DisplaySource has to be REGISTERED into Create's
// DISPLAY_SOURCE registry — that is what gives it an id, and therefore a name to show in the
// Display Link's dropdown — and it has to be ASSIGNED to something, which is what makes the
// Link offer it at all when you point it at this block. Registration without assignment is a
// source no Link will ever list; assignment without registration crashes on getId().
//
// Assigned BY_BLOCK_ENTITY rather than BY_BLOCK. DisplaySource.getAll concatenates both
// lists, so registering in both would show every source twice in the dropdown, and every one
// of these reads block entity state that a BlockState cannot answer for.
//
// WHY FIVE AND NOT ONE. A Display Link writes to nixie tubes, signs, flap displays and
// display boards, and those have wildly different room: a nixie tube is a handful of digits,
// a sign is four short lines, a display board is a wall. The four single-line sources are
// each one fact, so they fit anywhere including a nixie tube; the summary is the wall
// version. Create's own catalogue is built the same way and for the same reason — compare
// ItemCountDisplaySource against StationSummaryDisplaySource.
//
// All five read through the block entity's public getters, which answer correctly on both
// sides: the server reads the vault directly, the client reads the mirrors synced by
// MechanicalBrokerBlockEntity.write's clientPacket branch. That matters because the Display
// Link's configuration screen previews a source client-side, and a source that answered zero
// there would look broken while working perfectly on the sign.
public final class BrokerDisplaySources {
    public static final DeferredRegister<DisplaySource> DISPLAY_SOURCES =
            DeferredRegister.create(CreateRegistries.DISPLAY_SOURCE, theE.MODID);

    // Names are `broker_*` rather than bare `stock`/`funds`: the ids share a namespace with
    // anything else this mod ever puts on a Display Link, and "Stock" alone in a dropdown
    // next to Create's own entries says nothing about what it is stock OF.
    public static final DeferredHolder<DisplaySource, BrokerStockDisplaySource> STOCK =
            DISPLAY_SOURCES.register("broker_stock", BrokerStockDisplaySource::new);

    public static final DeferredHolder<DisplaySource, BrokerFundsDisplaySource> FUNDS =
            DISPLAY_SOURCES.register("broker_funds", BrokerFundsDisplaySource::new);

    public static final DeferredHolder<DisplaySource, BrokerGoodDisplaySource> GOOD =
            DISPLAY_SOURCES.register("broker_good", BrokerGoodDisplaySource::new);

    public static final DeferredHolder<DisplaySource, BrokerStatusDisplaySource> STATUS =
            DISPLAY_SOURCES.register("broker_status", BrokerStatusDisplaySource::new);

    public static final DeferredHolder<DisplaySource, BrokerSummaryDisplaySource> SUMMARY =
            DISPLAY_SOURCES.register("broker_summary", BrokerSummaryDisplaySource::new);

    private BrokerDisplaySources() {
    }

    // Forces class initialization so the DeferredRegister entries exist before the registry
    // events fire. Called from the mod constructor.
    public static void init() {
    }

    // Deferred to enqueueWork for the same reason the stress impact is
    // (MechanicalBrokers.registerStressValues): SimpleRegistry.Multi is shared mutable state
    // and common setup runs in parallel across mods.
    public static void assignToBroker(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            var type = MechanicalBrokers.BLOCK_ENTITY_TYPE.get();
            DisplaySource.BY_BLOCK_ENTITY.add(type, STOCK.get());
            DisplaySource.BY_BLOCK_ENTITY.add(type, FUNDS.get());
            DisplaySource.BY_BLOCK_ENTITY.add(type, GOOD.get());
            DisplaySource.BY_BLOCK_ENTITY.add(type, STATUS.get());
            DisplaySource.BY_BLOCK_ENTITY.add(type, SUMMARY.get());
        });
    }

    // The Broker a Display Link is pointed at, or null if it is pointed at something else.
    //
    // Null is a real case rather than a defensive habit: a Link keeps its configured source
    // across a block being broken and replaced, so a source can absolutely be asked about a
    // position that is now a chest. Every source below answers with a blank line instead of
    // throwing, which leaves the sign showing nothing rather than spamming the log once per
    // refresh.
    @Nullable
    public static MechanicalBrokerBlockEntity brokerOf(DisplayLinkContext context) {
        return context.getSourceBlockEntity() instanceof MechanicalBrokerBlockEntity broker
                ? broker : null;
    }

    // Thousands separators, matching the configuration dialogue. A Broker deals in numbers up
    // to 2,048 units and treasury-scale spur figures, and an unseparated "1204830" on a
    // display board is unreadable at the distance a display board is read from.
    public static MutableComponent number(long value) {
        return Component.literal(String.format(java.util.Locale.ROOT, "%,d", value));
    }
}
