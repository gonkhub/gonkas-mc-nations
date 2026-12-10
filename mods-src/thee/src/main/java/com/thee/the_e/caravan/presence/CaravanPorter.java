package com.thee.the_e.caravan.presence;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

// The visible half of a caravan: one porter walking the road with the cargo on its back.
//
// THIS ENTITY IS A VIEW, NEVER THE TRUTH. The shipment lives in the Caravan record in
// SettlementData; this is what you see when you happen to be standing where that record
// says the caravan currently is. Everything below follows from that one fact:
//
//   - It is NEVER SAVED (shouldBeSaved() == false). A caravan that was materialised when
//     the server stopped must not come back as a second copy of itself on boot, and the
//     record already knows where it should be. This is also, for free, the whole answer to
//     "what happens on restart mid-journey": the entities evaporate, the record does not.
//   - Its container is POPULATED FROM the record and never written back. A player cannot
//     take anything out of it, because an inventory that could be emptied would be a second
//     place cargo lives, and two places means duplication or loss the first time they
//     disagree.
//   - Killing it does not edit this object's state; it asks CaravanPresence to resolve the
//     loss against the record. The entity is incapable of changing the outcome on its own.
public class CaravanPorter extends PathfinderMob {
    @Nullable
    private UUID caravanId;
    private final SimpleContainer cargo = new SimpleContainer(27);
    private String originName = "";
    private String destinationName = "";

    public CaravanPorter(EntityType<? extends CaravanPorter> type, Level level) {
        super(type, level);
        // No goals are registered at all. The porter's position is written by
        // CaravanPresence from the record's own clock, so pathfinding would be a second
        // opinion about where it is - and a slower, more expensive one that could wander
        // off the route the record says it is on.
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder createAttributes() {
        // 40 HP since 1.47.0 (was 20, a villager's). A porter is the one place a shipment
        // can be taken by force, and at 20 a stray skeleton volley or a creeper could end a
        // trade nobody was trying to rob. 40 still falls to a deliberate ambush in iron gear
        // within seconds, so banditry stays a real choice, but the porter no longer dies to
        // the scenery. This was NEVER the suffocation fix. Those deaths are fixed at the
        // root in CaravanPresence.standingSpot.
        //
        // MOVEMENT_SPEED is not the caravan's speed, and changing it does nothing: the porter
        // has no goals and is placed by CaravanPresence. Speed lives in CaravanService's
        // BASE_TICKS / TICKS_PER_BLOCK / MAX_TICKS.
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 40.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.3D)
                .add(Attributes.FOLLOW_RANGE, 0.0D);
    }

    public void describe(UUID caravanId, String originName, String destinationName) {
        this.caravanId = caravanId;
        this.originName = originName;
        this.destinationName = destinationName;
        setCustomName(Component.literal(originName + " → " + destinationName));
        setCustomNameVisible(true);
    }

    @Nullable
    public UUID caravanId() {
        return caravanId;
    }

    // Fills the visible hold from the record. Called once at materialisation; the stacks
    // here are copies and nothing downstream reads them back.
    public void loadCargoView(Map<net.minecraft.world.item.Item, Integer> contents) {
        cargo.clearContent();
        ItemStack biggest = ItemStack.EMPTY;
        for (Map.Entry<net.minecraft.world.item.Item, Integer> entry : contents.entrySet()) {
            int left = entry.getValue();
            if (left > biggest.getCount()) {
                biggest = new ItemStack(entry.getKey(), Math.min(left, entry.getKey().getDefaultMaxStackSize()));
            }
            while (left > 0) {
                int take = Math.min(left, entry.getKey().getDefaultMaxStackSize());
                if (!cargo.canAddItem(new ItemStack(entry.getKey(), take))) {
                    break;
                }
                cargo.addItem(new ItemStack(entry.getKey(), take));
                left -= take;
            }
        }
        // Worn, not just held: a crate on the back reads as "this one is carrying something"
        // from much further away than an item in a hand does, which matters for a thing you
        // are meant to notice crossing a field.
        setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.CHEST));
        setItemSlot(EquipmentSlot.MAINHAND, biggest);
        setDropChance(EquipmentSlot.HEAD, 0.0F);
        setDropChance(EquipmentSlot.MAINHAND, 0.0F);
    }

    public List<ItemStack> cargoView() {
        return cargo.removeAllItems();
    }

    // Right-click reads the waybill. Deliberately NOT an openable container: see the class
    // header - a hold a player could empty would be a second place the cargo lives.
    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        player.sendSystemMessage(Component.literal(originName + " → " + destinationName)
                .withStyle(ChatFormatting.AQUA));
        for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
            ItemStack stack = cargo.getItem(slot);
            if (!stack.isEmpty()) {
                player.sendSystemMessage(Component.literal("  " + stack.getCount() + " x ")
                        .append(stack.getHoverName()));
            }
        }
        return InteractionResult.CONSUME;
    }

    // NOTHING ON THE ROAD HURTS A PORTER (thee 1.62.0, #103; user, 2026-12-09: "caravans
    // shouldn't get sacked and destroyed, just get rid of that"). No player, mob, fall or fire
    // takes a shipment any more; only damage that ignores invulnerability (/kill, the void)
    // still lands, so an operator can clear a stuck one.
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!source.is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return false;
        }
        return super.hurt(source, amount);
    }

    // Killed on the road. The record decides what that means; this only reports it.
    @Override
    public void die(DamageSource cause) {
        super.die(cause);
        if (!level().isClientSide() && caravanId != null) {
            CaravanPresence.porterKilled(this, caravanId);
        }
    }

    // Never written to the region file. The whole hybrid model depends on this.
    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    // Positioned by CaravanPresence, so it must not drift on its own.
    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(net.minecraft.world.entity.Entity other) {
    }
}
