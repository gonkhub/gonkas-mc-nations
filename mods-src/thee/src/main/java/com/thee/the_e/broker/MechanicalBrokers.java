package com.thee.the_e.broker;

import com.simibubi.create.api.stress.BlockStressValues;

import com.thee.the_e.theE;

import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;

// Registration for the Mechanical Broker. Uses the shared
// theE.BLOCKS/ITEMS/BLOCK_ENTITY_TYPES registers, same init()-forces-class-load pattern —
// extended with the three things a Create machine needs that a plain block does not: a stress
// impact, an item handler capability, and a menu (registered next door in BrokerMenus).
public final class MechanicalBrokers {
    // 4 stress units per RPM, as specified. For scale, that is the same order as a Create
    // Mechanical Press: a Broker is a real load on a network, not a decoration, and a wall of
    // them needs generating capacity behind it.
    //
    // Consumed continuously while connected, exactly like every other Create machine — the
    // cost is for HAVING a Broker on the network, not for each trade. Charging per trade
    // would make the block free to run for the four minutes and fifty seconds a scan interval
    // spends idle, which is not what a stress budget is for.
    public static final double STRESS_IMPACT = 4.0D;

    public static final DeferredBlock<MechanicalBrokerBlock> BLOCK = theE.BLOCKS.registerBlock(
            "mechanical_broker", MechanicalBrokerBlock::new,
            BlockBehaviour.Properties.ofFullCopy(Blocks.COPPER_BLOCK)
                    .sound(SoundType.COPPER)
                    // Pistons must not be able to shove a Broker with a bank card and two
                    // thousand ingots inside it: a moved block entity would either lose the
                    // contents or arrive somewhere its settlement no longer serves, and
                    // Create contraptions would happily carry one around otherwise.
                    .pushReaction(net.minecraft.world.level.material.PushReaction.BLOCK));

    public static final DeferredItem<net.minecraft.world.item.BlockItem> ITEM =
            theE.ITEMS.registerSimpleBlockItem(BLOCK);

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<MechanicalBrokerBlockEntity>>
            BLOCK_ENTITY_TYPE = theE.BLOCK_ENTITY_TYPES.register("mechanical_broker",
                    // Qualified rather than a bare BLOCK_ENTITY_TYPE: javac reads a simple
                    // name inside a field's own initializer as an illegal self-reference even
                    // when it only runs later, from inside the lambda.
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new MechanicalBrokerBlockEntity(
                                    MechanicalBrokers.BLOCK_ENTITY_TYPE.get(), pos, state),
                            BLOCK.get()).build(null));

    private MechanicalBrokers() {
    }

    // Forces class initialization so the DeferredRegister entries above exist before the
    // registry events fire. Called from the mod constructor.
    public static void init() {
    }

    // Create reads stress impacts out of a SimpleRegistry rather than a data map in 6.0, so
    // this is a plain registration and not a datapack file. Deferred to enqueueWork because
    // the registry is shared mutable state and common setup runs in parallel.
    public static void registerStressValues(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> BlockStressValues.IMPACTS.register(BLOCK.get(), () -> STRESS_IMPACT));
    }

    // The whole reason a funnel, a chute, a mechanical arm or a hopper can talk to this block
    // at all. NeoForge hands out neoforge:item_handler only for a hardcoded list of vanilla
    // block entities, so a mod's own container is invisible to Create until it says this —
    // the same lesson the deleted Villager Overhaul facade recorded, learned there when a
    // player reported that funnels would not feed a Trading Hall.
    //
    // Side-agnostic: the Broker takes goods and coin from any face. The one thing NOT exposed
    // is the card slot, which BrokerItemHandler leaves out of the handler entirely.
    public static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, BLOCK_ENTITY_TYPE.get(),
                (blockEntity, side) -> blockEntity.itemHandler());
    }

    // Put in vanilla's Functional Blocks tab rather than one of Create's. This mod registers
    // no creative tab of its own (see theE.java on why the MDK's example tab was removed),
    // and a machine nobody can find in creative is a support question waiting to happen.
    public static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(ITEM);
        }
    }
}
