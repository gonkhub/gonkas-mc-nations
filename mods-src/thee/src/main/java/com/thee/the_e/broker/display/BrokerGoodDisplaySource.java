package com.thee.the_e.broker.display;

import com.simibubi.create.content.redstone.displayLink.DisplayLinkContext;
import com.simibubi.create.content.redstone.displayLink.source.SingleLineDisplaySource;
import com.simibubi.create.content.redstone.displayLink.target.DisplayTargetStats;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// What a Mechanical Broker deals in — the name of its filtered good.
//
// The point of this one is a rack of Brokers with a sign over each. The stock number above a
// row of identical brass boxes tells you how full they are and nothing about which is which,
// and walking down the line squinting at value boxes is exactly the chore a Display Link is
// for.
//
// Falls back to whatever is physically in the vault when no filter is set, which is only
// reachable in one state — a Broker whose filter was cleared while it still held stock cannot
// exist (MechanicalBrokerBlockEntity.acceptsFilter refuses it), but a Broker loaded from a
// world saved before its filter was set can. Naming the contents there beats naming nothing.
public class BrokerGoodDisplaySource extends SingleLineDisplaySource {
    @Override
    protected MutableComponent provideLine(DisplayLinkContext context, DisplayTargetStats stats) {
        MechanicalBrokerBlockEntity broker = BrokerDisplaySources.brokerOf(context);
        if (broker == null) {
            return Component.empty();
        }
        Item good = broker.filteredItem() != Items.AIR ? broker.filteredItem() : broker.storedGood();
        return good == Items.AIR
                ? Component.translatable("thee.broker.no_filter")
                : new ItemStack(good).getHoverName().copy();
    }

    @Override
    protected boolean allowsLabeling(DisplayLinkContext context) {
        return true;
    }
}
