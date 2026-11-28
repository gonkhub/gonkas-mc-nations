package com.thee.the_e.market;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;

// What counts as "gear" for item 5's purposes, and where it goes on a body.
//
// Deliberately a short, explicit class list rather than a broad interface check. `Equipable`
// alone would catch armour and shields (both implement it) but not swords, axes or tridents
// - none of which have a body-slot interface in vanilla, since a player just holds them.
// `TieredItem` would catch those three but ALSO pickaxes/shovels/hoes, which is exactly the
// "harvesting tools" villagers were asked not to bother with (§6.7a note, 2026-07-29):
// PickaxeItem/ShovelItem/HoeItem/AxeItem all extend DiggerItem extends TieredItem, so a
// class check wide enough to include swords is also wide enough to include a mining
// pickaxe unless the harvesting tools are named and excluded specifically. Axes are kept as
// weapons on purpose - they hit hard and are a normal backup melee choice - while the other
// three DiggerItem subtypes are not listed here at all, so they are simply never "wanted".
public final class GearGoods {
    private GearGoods() {
    }

    public static boolean isGear(Item item) {
        return item instanceof ArmorItem
                || item instanceof ShieldItem
                || item instanceof SwordItem
                || item instanceof AxeItem
                || item instanceof TridentItem;
    }

    // The body slot a piece of gear belongs in. Armour and shields answer this themselves
    // via Equipable; swords/axes/tridents have no such interface in vanilla (a player just
    // holds them), so they are mapped to MAINHAND explicitly. Null for anything that is not
    // gear at all.
    @Nullable
    public static EquipmentSlot slotFor(Item item) {
        if (item instanceof Equipable equipable) {
            return equipable.getEquipmentSlot();
        }
        if (item instanceof SwordItem || item instanceof AxeItem || item instanceof TridentItem) {
            return EquipmentSlot.MAINHAND;
        }
        return null;
    }
}
