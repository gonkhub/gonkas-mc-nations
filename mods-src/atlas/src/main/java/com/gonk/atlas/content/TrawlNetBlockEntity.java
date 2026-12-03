package com.gonk.atlas.content;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

// The trawl net's nine-slot catch (#59). A plain container, so hoppers work, plus the item-handler
// capability for Create's funnels and chutes.
public final class TrawlNetBlockEntity extends BaseContainerBlockEntity {
    private NonNullList<ItemStack> items = NonNullList.withSize(9, ItemStack.EMPTY);

    public TrawlNetBlockEntity(BlockPos pos, BlockState state) {
        super(OceanContent.TRAWL_NET_ENTITY.get(), pos, state);
    }

    static void capabilities(RegisterCapabilitiesEvent e) {
        e.registerBlockEntity(Capabilities.ItemHandler.BLOCK, OceanContent.TRAWL_NET_ENTITY.get(),
                (be, side) -> new InvWrapper(be));
    }

    // Puts a catch into the net; false (and nothing changed) when it does not fit.
    public boolean offer(ItemStack stack) {
        int room = 0;
        for (ItemStack in : items) {
            if (in.isEmpty()) {
                room += stack.getMaxStackSize();
            } else if (ItemStack.isSameItemSameComponents(in, stack)) {
                room += in.getMaxStackSize() - in.getCount();
            }
        }
        if (room < stack.getCount()) {
            return false;
        }
        ItemStack left = stack.copy();
        for (int i = 0; i < items.size() && !left.isEmpty(); i++) {
            final ItemStack in = items.get(i);
            if (!in.isEmpty() && ItemStack.isSameItemSameComponents(in, left)) {
                final int move = Math.min(left.getCount(), in.getMaxStackSize() - in.getCount());
                in.grow(move);
                left.shrink(move);
            }
        }
        for (int i = 0; i < items.size() && !left.isEmpty(); i++) {
            if (items.get(i).isEmpty()) {
                items.set(i, left);
                left = ItemStack.EMPTY;
            }
        }
        setChanged();
        return left.isEmpty();
    }

    public boolean full() {
        for (ItemStack s : items) {
            if (s.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected Component getDefaultName() {
        return Component.translatable("block.atlas.trawl_net");
    }

    @Override
    protected NonNullList<ItemStack> getItems() {
        return items;
    }

    @Override
    protected void setItems(NonNullList<ItemStack> list) {
        items = list;
    }

    @Override
    protected AbstractContainerMenu createMenu(int id, Inventory inv) {
        return new DispenserMenu(id, inv, this);
    }

    @Override
    public int getContainerSize() {
        return 9;
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        items = NonNullList.withSize(getContainerSize(), ItemStack.EMPTY);
        ContainerHelper.loadAllItems(tag, items, registries);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, items, registries);
    }
}
