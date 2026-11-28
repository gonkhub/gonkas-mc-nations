package com.thee.the_e.broker;

import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

// The Broker's Create-facing item capability: what a funnel, a chute, a mechanical arm or a
// hopper sees when it looks at the block.
//
// Exposes the vault's goods and coin slots and NOT the card slot. A bank card is a
// credential, not cargo — a Broker whose card could be vacuumed out by a stray funnel would
// lose access to its account silently, halfway through a build, with no message and nothing
// obviously wrong. Players put the card in by hand through the configuration dialogue and
// take it out the same way.
//
// insertItem re-asks canPlaceItem before delegating. NeoForge's InvWrapper is believed to
// consult it already, but this handler is the only thing standing between an automated line
// and the invariant that a Broker holds exactly one good — "believed to" is not the standard
// for that, and a redundant check costs nothing.
public class BrokerItemHandler extends InvWrapper {
    private final BrokerVault vault;

    public BrokerItemHandler(BrokerVault vault) {
        super(vault);
        this.vault = vault;
    }

    @Override
    public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
        if (stack.isEmpty() || slot < 0 || slot >= BrokerVault.SIZE || !vault.canPlaceItem(slot, stack)) {
            return stack;
        }
        return super.insertItem(slot, stack, simulate);
    }
}
