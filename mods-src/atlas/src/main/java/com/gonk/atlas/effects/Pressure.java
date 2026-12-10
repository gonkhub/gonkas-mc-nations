package com.gonk.atlas.effects;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

// Trench pressure on swimmers (#59). Nowhere in the shallows or the deeps: only with more than
// CRUSH_DEPTH blocks of water over the player's head, which only trenches have. Any diving helmet
// (Create's copper or netherite, or a modded one with "diving_helmet" in its name) holds it off
// completely; so does being inside a vehicle's hull, which is what a submarine is for. Without one it hurts every
// second, harder the longer it lasts. Not affected by region protection: it is the sea, not a
// hazard roll.
public final class Pressure {
    public static final int CRUSH_DEPTH = 95;
    private static final int SCAN = 160;

    private Pressure() {
    }

    // Blocks of water above the player's eyes, counted up to the first non-water block.
    public static int waterAbove(ServerLevel level, ServerPlayer p) {
        return waterAbove(level, BlockPos.containing(p.getEyePosition()));
    }

    public static int waterAbove(ServerLevel level, BlockPos from) {
        final BlockPos.MutableBlockPos pos = from.mutable();
        int n = 0;
        while (n < SCAN && level.getFluidState(pos).is(FluidTags.WATER)) {
            n++;
            pos.move(0, 1, 0);
        }
        return n;
    }

    // Inside a submarine. Sable leaves the sea in the world where a hull sits (it only hides it), so
    // without this a crew in a dry submarine would be crushed: the hull takes the pressure instead,
    // and Deep Seas cracks it if its blocks are not rated for the depth (HullTiers).
    static boolean insideHull(ServerPlayer p) {
        return net.neoforged.fml.ModList.get().isLoaded("sable") && HookSable.within(p, 0.25);
    }

    public static boolean suited(ServerPlayer p) {
        final ItemStack head = p.getItemBySlot(EquipmentSlot.HEAD);
        return !head.isEmpty() && BuiltInRegistries.ITEM.getKey(head.getItem()).getPath().contains("diving_helmet");
    }

    // A diving suit (#91): a diving helmet with at least one more piece of diving gear on - Create's
    // backtank or diving boots, Deep Seas' diving chestplate or leggings. It keeps frigid and
    // poisoned water off the wearer.
    public static boolean divingSuit(ServerPlayer p) {
        if (!suited(p)) {
            return false;
        }
        for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            final ItemStack worn = p.getItemBySlot(slot);
            if (worn.isEmpty()) {
                continue;
            }
            final String path = BuiltInRegistries.ITEM.getKey(worn.getItem()).getPath();
            if (path.contains("diving") || path.contains("backtank")) {
                return true;
            }
        }
        return false;
    }

    static void tick(ServerPlayer p, ServerLevel level, RegionTicker.State s) {
        if (p.isCreative() || p.isSpectator() || !p.isAlive() || waterAbove(level, p) <= CRUSH_DEPTH) {
            s.pressure = 0;
            return;
        }
        // Down in a trench, however they got there (#106).
        com.gonk.atlas.server.Explorer.trench(p);
        if (suited(p) || insideHull(p)) {
            s.pressure = 0;
            return;
        }
        // Never in the grace after joining, respawning or teleporting: a crew logging in aboard a
        // sunken submarine stands in the trench's water until Sable has loaded the hull around them.
        if (level.getGameTime() < s.graceUntil) {
            s.pressure = 0;
            return;
        }
        s.pressure++;
        if (s.pressure == 1) {
            p.displayClientMessage(Component.literal("The pressure is crushing you. A diving helmet would hold it off.")
                    .withStyle(ChatFormatting.DARK_AQUA), true);
        }
        final float amount = s.pressure < 5 ? 2.0f : s.pressure < 10 ? 4.0f : 8.0f;
        p.hurt(RegionDamage.of(level, "pressure", "was crushed by the deep", ""), amount);
        s.hurtThisSecond = true;
    }
}
