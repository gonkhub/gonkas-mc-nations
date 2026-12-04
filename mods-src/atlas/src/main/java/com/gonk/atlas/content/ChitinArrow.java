package com.gonk.atlas.content;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

// A Chitin Arrow (#71): a little harder-hitting than an arrow, goes through PIERCE more mobs than
// it otherwise would (on top of a Piercing crossbow's), and its damage ignores armor (the
// atlas:chitin_arrow damage type is in minecraft:bypasses_armor; ArrowDamageMixin gives it).
public class ChitinArrow extends AbstractArrow {
    static final int PIERCE = 3;
    static final double DAMAGE = 2.5;

    public ChitinArrow(EntityType<? extends ChitinArrow> type, Level level) {
        super(type, level);
        setBaseDamage(DAMAGE);
    }

    public ChitinArrow(Level level, LivingEntity owner, ItemStack pickup, ItemStack weapon) {
        super(ChitinGear.CHITIN_ARROW_ENTITY.get(), owner, level, pickup, weapon);
        setBaseDamage(DAMAGE);
        pierce();
    }

    public ChitinArrow(Level level, double x, double y, double z, ItemStack pickup, ItemStack weapon) {
        super(ChitinGear.CHITIN_ARROW_ENTITY.get(), x, y, z, level, pickup, weapon);
        setBaseDamage(DAMAGE);
        pierce();
    }

    private void pierce() {
        ((com.gonk.atlas.mixin.AbstractArrowAccessor) this).atlas$setPierceLevel((byte) Math.min(127, getPierceLevel() + PIERCE));
    }

    @Override
    protected ItemStack getDefaultPickupItem() {
        return new ItemStack(ChitinGear.CHITIN_ARROW.get());
    }
}
