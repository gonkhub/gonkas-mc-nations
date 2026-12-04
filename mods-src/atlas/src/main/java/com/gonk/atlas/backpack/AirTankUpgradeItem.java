package com.gonk.atlas.backpack;

import java.util.Optional;

import org.apache.commons.lang3.function.TriFunction;

import com.tiviacz.travelersbackpack.inventory.UpgradeManager;
import com.tiviacz.travelersbackpack.inventory.upgrades.UpgradeBase;
import com.tiviacz.travelersbackpack.items.upgrades.UpgradeItem;

import net.minecraft.world.item.ItemStack;

// The Air Tank upgrade's item (#71). Its tooltip line is item.travelersbackpack.atlas_air_tank_upgrade_tooltip.
public class AirTankUpgradeItem extends UpgradeItem {
    public AirTankUpgradeItem(Properties properties) {
        super(properties, "atlas_air_tank_upgrade");
    }

    @Override
    public Class<? extends UpgradeBase<?>> getUpgradeClass() {
        return AirTankUpgrade.class;
    }

    @Override
    public TriFunction<UpgradeManager, Integer, ItemStack, Optional<? extends UpgradeBase<?>>> getUpgrade() {
        return (manager, slot, stack) -> Optional.of(new AirTankUpgrade(manager, slot));
    }
}
