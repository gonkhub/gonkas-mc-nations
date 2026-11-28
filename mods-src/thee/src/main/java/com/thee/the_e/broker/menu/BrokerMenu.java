package com.thee.the_e.broker.menu;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.broker.BrokerMode;
import com.thee.the_e.broker.BrokerVault;
import com.thee.the_e.broker.MechanicalBrokerBlockEntity;
import com.thee.the_e.market.NumismaticsIntegration;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// The Mechanical Broker's configuration dialogue, server side.
//
// WHY THE VAULT IS NOT SLOTS. The Broker's 32 goods slots are not in this menu and are not
// drawn. Same call SettlementMarketMenu makes about a settlement warehouse and for a
// stronger reason here: a vault holding one good has exactly two facts worth showing —
// how much, and of what — and a grid of thirty-two identical iron stacks communicates
// neither better than the line "1,240 / 2,048 Iron Ingot" does. Goods move through this
// block by funnel, chute or arm, which is the entire point of it being a Create machine.
// Create's own Item Vault has no screen at all; this one has a screen because the settings
// need one, not because the storage does.
//
// What IS a slot is what a player has to handle personally: the till, so takings can be
// collected from a cardless Broker, and the card slot, which is deliberately unreachable
// from the item capability (BrokerItemHandler) so no stray funnel can pull a machine's bank
// access out of it.
//
// Shift-clicking a matching stack still loads the vault — see quickMoveStack. A hidden
// inventory that could only be filled by machine would be a trap the first time someone
// tried to prime a Broker by hand.
//
// The dialogue does NOT hold the filter. That lives on the block face as a Create value box,
// the way a Threshold Switch's does, which is what the block was asked to look like.
public class BrokerMenu extends AbstractContainerMenu {
    // Layout, shared with BrokerScreen so the two cannot drift. Same discipline
    // SettlementMarketMenu keeps its INVENTORY_X/Y under, and for the same reason: every
    // string this screen draws is painted after the widgets, so a text box and a button that
    // share a rectangle do not resolve, they just look broken.
    public static final int IMAGE_WIDTH = 176;
    public static final int IMAGE_HEIGHT = 208;

    public static final int TITLE_Y = 6;
    public static final int SERVING_Y = 18;
    public static final int STORED_Y = 28;
    public static final int BAR_Y = 38;
    public static final int BAR_X = 8;
    public static final int BAR_WIDTH = IMAGE_WIDTH - 16;
    public static final int BAR_HEIGHT = 5;
    public static final int CONTROLS_Y = 48;
    public static final int CONTROLS_HEIGHT = 16;
    public static final int MODE_BUTTON_X = 8;
    public static final int MODE_BUTTON_WIDTH = 52;
    // One Create ScrollInput, filling the row to the right of the mode button. It replaced a
    // [-64][-1] <value> [+1][+64] keypad: a scroll wheel with a shift modifier is how every
    // Create block sets a number, and five widgets to do it was both more screen and less
    // familiar than the one the player already knows.
    public static final int TARGET_X = 64;
    public static final int TARGET_WIDTH = IMAGE_WIDTH - 8 - TARGET_X;
    public static final int STATUS_Y = 70;
    public static final int TILL_LABEL_Y = 82;
    public static final int TILL_Y = 92;
    public static final int TILL_X = 8;
    public static final int CARD_X = TILL_X + BrokerVault.COIN_SLOTS * 18;
    public static final int INVENTORY_LABEL_Y = 114;
    public static final int INVENTORY_X = 8;
    public static final int INVENTORY_Y = 124;
    public static final int HOTBAR_Y = 182;

    // Vanilla's own menu-button channel, which is the right tool for a control that carries no
    // value: the packet already exists and is already validated against "does this player have
    // this menu open". The buy target does NOT use it — a ScrollInput reports an absolute
    // number, so it goes through BrokerNetwork.SetBuyTarget instead.
    public static final int BUTTON_TOGGLE_MODE = 0;

    private final BlockPos pos;
    // Null on the client only when the block entity has not arrived yet, which the screen
    // renders as an empty dialogue rather than crashing.
    @Nullable
    private final MechanicalBrokerBlockEntity broker;

    public static BrokerMenu server(int containerId, Inventory inventory, MechanicalBrokerBlockEntity broker) {
        return new BrokerMenu(containerId, inventory, broker.getBlockPos(), broker,
                broker.vault(), broker.cardSlot());
    }

    // Client constructor. The block entity is looked up in the client level rather than
    // streamed: it is already synced (MechanicalBrokerBlockEntity.write's clientPacket
    // branch), so streaming a second copy into the menu would be two sources of truth for
    // the same five numbers.
    public BrokerMenu(int containerId, Inventory inventory, RegistryFriendlyByteBuf buffer) {
        this(containerId, inventory, buffer.readBlockPos(), null, null, null);
    }

    private BrokerMenu(int containerId, Inventory inventory, BlockPos pos,
            @Nullable MechanicalBrokerBlockEntity serverBroker,
            @Nullable Container serverVault, @Nullable Container serverCard) {
        super(BrokerMenus.MECHANICAL_BROKER.get(), containerId);
        this.pos = pos;

        MechanicalBrokerBlockEntity resolved = serverBroker;
        if (resolved == null && inventory.player.level().getBlockEntity(pos)
                instanceof MechanicalBrokerBlockEntity clientBroker) {
            resolved = clientBroker;
        }
        this.broker = resolved;

        // On the client the slots are backed by the block entity's own containers where it is
        // available, so canPlaceItem answers the same question on both sides; the scratch
        // containers are the fallback for the frame or two before the block entity lands.
        Container vault = serverVault != null ? serverVault
                : (resolved != null ? resolved.vault() : new SimpleContainer(BrokerVault.SIZE));
        Container card = serverCard != null ? serverCard
                : (resolved != null ? resolved.cardSlot() : new SimpleContainer(1));

        for (int i = 0; i < BrokerVault.COIN_SLOTS; i++) {
            addSlot(new RestrictedSlot(vault, BrokerVault.GOODS_SLOTS + i, TILL_X + i * 18, TILL_Y));
        }
        addSlot(new RestrictedSlot(card, 0, CARD_X, TILL_Y));

        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                addSlot(new Slot(inventory, column + row * 9 + 9,
                        INVENTORY_X + column * 18, INVENTORY_Y + row * 18));
            }
        }
        for (int column = 0; column < 9; column++) {
            addSlot(new Slot(inventory, column, INVENTORY_X + column * 18, HOTBAR_Y));
        }
    }

    // Vanilla's Slot.mayPlace answers true unconditionally and never consults the container,
    // so the till would happily accept cobblestone without this.
    private static class RestrictedSlot extends Slot {
        RestrictedSlot(Container container, int index, int x, int y) {
            super(container, index, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return container.canPlaceItem(getContainerSlot(), stack);
        }
    }

    @Nullable
    public MechanicalBrokerBlockEntity broker() {
        return broker;
    }

    public BlockPos pos() {
        return pos;
    }

    private static final int TILL_FIRST = 0;
    private static final int CARD_INDEX = BrokerVault.COIN_SLOTS;
    private static final int PLAYER_FIRST = CARD_INDEX + 1;
    private static final int PLAYER_LAST = PLAYER_FIRST + 36;

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();

        // Out of the machine: straight back to the player, standard behaviour.
        if (index < PLAYER_FIRST) {
            ItemStack copy = stack.copy();
            if (!moveItemStackTo(stack, PLAYER_FIRST, PLAYER_LAST, true)) {
                return ItemStack.EMPTY;
            }
            slot.set(stack.isEmpty() ? ItemStack.EMPTY : stack);
            slot.onTake(player, stack);
            return copy;
        }

        // Into the machine, in the order a player means it: a card is a card, money is money,
        // and anything the filter accepts is a shipment.
        if (NumismaticsIntegration.isCard(stack)) {
            return moveOrNothing(slot, stack, CARD_INDEX, CARD_INDEX + 1);
        }
        if (BrokerVault.isCurrency(stack)) {
            return moveOrNothing(slot, stack, TILL_FIRST, CARD_INDEX);
        }
        return loadVault(player, slot, stack);
    }

    private ItemStack moveOrNothing(Slot slot, ItemStack stack, int from, int to) {
        ItemStack copy = stack.copy();
        if (!moveItemStackTo(stack, from, to, false)) {
            return ItemStack.EMPTY;
        }
        slot.setChanged();
        return copy;
    }

    // Shift-clicking goods into a vault that has no slots on this screen. moveItemStackTo
    // cannot help — there is nothing to move them to — so the insert is done against the
    // container directly.
    //
    // Server only. The client's copy of the vault is deliberately not synced (only its
    // totals are), so letting the client predict this move would make a stack vanish from
    // the player's inventory into a container the client cannot see, and stay vanished until
    // the next resync. Returning EMPTY here leaves the client showing the stack where it was
    // for the tick or two before the server's slot update arrives, which is the correct
    // direction to be wrong in.
    private ItemStack loadVault(Player player, Slot slot, ItemStack stack) {
        if (broker == null || player.level().isClientSide) {
            return ItemStack.EMPTY;
        }
        Container vault = broker.vault();
        ItemStack copy = stack.copy();
        int remaining = stack.getCount();

        for (int target = 0; target < BrokerVault.GOODS_SLOTS && remaining > 0; target++) {
            if (!vault.canPlaceItem(target, stack)) {
                continue;
            }
            ItemStack existing = vault.getItem(target);
            if (existing.isEmpty()) {
                ItemStack placed = stack.copy();
                int room = Math.min(remaining, placed.getMaxStackSize());
                placed.setCount(room);
                vault.setItem(target, placed);
                remaining -= room;
            } else if (ItemStack.isSameItemSameComponents(existing, stack)
                    && existing.getCount() < existing.getMaxStackSize()) {
                int room = Math.min(remaining, existing.getMaxStackSize() - existing.getCount());
                existing.grow(room);
                vault.setItem(target, existing);
                remaining -= room;
            }
        }

        if (remaining == copy.getCount()) {
            return ItemStack.EMPTY;
        }
        stack.setCount(remaining);
        slot.set(remaining <= 0 ? ItemStack.EMPTY : stack);
        vault.setChanged();
        broker.notifyUpdate();
        return copy;
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (broker == null || player.level().isClientSide) {
            return false;
        }
        if (id == BUTTON_TOGGLE_MODE) {
            broker.setMode(broker.mode().opposite());
            return true;
        }
        return false;
    }

    // Read by the screen for the "1,240 / 2,048 Iron Ingot" line. Falls back to the filter
    // when the vault is empty, so a freshly configured Broker still names what it deals in.
    public Item displayedGood() {
        if (broker == null) {
            return Items.AIR;
        }
        Item filtered = broker.filteredItem();
        return filtered != Items.AIR ? filtered : broker.storedGood();
    }

    public BrokerMode mode() {
        return broker == null ? BrokerMode.SELL : broker.mode();
    }

    @Override
    public boolean stillValid(Player player) {
        return broker != null && !broker.isRemoved()
                && player.level().getBlockEntity(pos) == broker
                && player.distanceToSqr(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D) <= 64.0D;
    }
}
