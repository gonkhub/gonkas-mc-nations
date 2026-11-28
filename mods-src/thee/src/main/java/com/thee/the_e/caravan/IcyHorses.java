package com.thee.the_e.caravan;

import net.minecraft.world.Container;
import net.minecraft.world.entity.animal.horse.AbstractHorse;

// Icy's Better Horses storage, for the caravan's carrying capacity (#7).
//
// Touches Icy's classes, so it is only ever reached after Mounts.icyLoaded() - the same lazy
// class-loading guard every other bridge in this mod uses. The guard lives OUTSIDE this class
// on purpose: loading this class at all makes the verifier resolve Icy's types (bh_getCartEntity
// returns a HorseCartEntity), which is a NoClassDefFoundError without the mod. Caught by the
// caravan-mount scenario on a lean dev server. Every name below was read off the
// shipped icys-better-horses 2.1.8 jar with javap:
//
//   IHorseData.of(AbstractHorse)
//   IHorseData.bh_hasChestGear() / bh_hasUpgradedSaddle() / bh_hasEnderChestGear()
//   IHorseData.bh_getChestRows()                 rows of 9 the chest gear opens
//   IHorseData.bh_getChestContainer()            a fixed 54-slot container; only rows*9 are used
//   IHorseData.bh_hasCartChest() / bh_getCartChestContainer()
//   IHorseData.bh_getCartEntity()                the HorseCartEntity bound to this horse
//
// The cart's chest lives ON THE HORSE (HorseCartEntity.chestContainer() resolves the horse and
// asks it), so it travels inside the horse's saved data and comes home with it.
final class IcyHorses {
    private IcyHorses() {
    }

    // Empty slots in the chest gear (saddlebags / Upgraded Saddle) and in the cart's chest.
    //
    // An ENDER chest is not counted: it is its owner's own ender inventory, not the horse's,
    // and loading a colony's goods into a player's ender chest would hand them the cargo.
    static int freeSlots(AbstractHorse horse) {
        final icy.betterhorses.net.IHorseData data = icy.betterhorses.net.IHorseData.of(horse);
        if (data == null) {
            return 0;
        }
        int free = 0;
        if ((data.bh_hasChestGear() || data.bh_hasUpgradedSaddle()) && !data.bh_hasEnderChestGear()) {
            free += empty(data.bh_getChestContainer(), data.bh_getChestRows() * 9);
        }
        if (data.bh_hasCartChest()) {
            final Container cart = data.bh_getCartChestContainer();
            if (cart != null) {
                free += empty(cart, cart.getContainerSize());
            }
        }
        return free;
    }

    // The cart entity rolling behind this horse, removed with it. Icy's respawns a cart for a
    // horse that has cart gear when the horse is back in the world, so the entity itself is
    // disposable; what matters (the chest, the cart type) is saved on the horse.
    static void discardCart(AbstractHorse horse) {
        final icy.betterhorses.net.IHorseData data = icy.betterhorses.net.IHorseData.of(horse);
        if (data == null) {
            return;
        }
        final net.minecraft.world.entity.Entity cart = data.bh_getCartEntity();
        if (cart != null && !cart.isRemoved()) {
            cart.discard();
        }
    }

    private static int empty(Container container, int slots) {
        if (container == null) {
            return 0;
        }
        final int limit = Math.min(slots, container.getContainerSize());
        int free = 0;
        for (int i = 0; i < limit; i++) {
            if (container.getItem(i).isEmpty()) {
                free++;
            }
        }
        return free;
    }
}
