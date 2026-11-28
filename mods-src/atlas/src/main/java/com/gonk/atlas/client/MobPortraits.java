package com.gonk.atlas.client;

import java.util.HashMap;
import java.util.Map;

import com.gonk.atlas.Atlas;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;

// A mob drawn as itself in the region tab, the way the inventory screen draws the player.
//
// One throwaway entity per type, created client side and never added to the level. Anything
// that cannot be made into a LivingEntity, or that throws while being made or drawn, is marked
// broken for the rest of the session and the tab falls back to its spawn egg. Modded mobs that
// expect to be ticked before they render are the usual reason for that.
final class MobPortraits {
    private static final Map<EntityType<?>, LivingEntity> entities = new HashMap<>();
    private static final Map<EntityType<?>, Boolean> broken = new HashMap<>();
    private static ClientLevel level;

    private MobPortraits() {
    }

    // Draws the mob centred in the box and returns true, or returns false having drawn nothing.
    static boolean draw(GuiGraphics gg, EntityType<?> type, int x, int y, int size) {
        final LivingEntity e = entity(type);
        if (e == null) {
            return false;
        }
        // Fit the larger of height and width to ~85% of the box, capped so small mobs
        // (silverfish, bees) do not fill it edge to edge.
        final float extent = Math.max(e.getBbHeight(), e.getBbWidth());
        final int scale = (int) Math.max(1, Math.min(size * 0.85f / Math.max(extent, 0.1f), size * 0.9f));
        try {
            // A slight three-quarter turn reads better than straight on.
            InventoryScreen.renderEntityInInventoryFollowsAngle(gg, x, y, x + size, y + size, scale, 0f, 0.6f,
                    -0.1f, e);
            return true;
        } catch (RuntimeException ex) {
            gg.disableScissor();
            markBroken(type, ex);
            return false;
        }
    }

    private static LivingEntity entity(EntityType<?> type) {
        final ClientLevel now = Minecraft.getInstance().level;
        if (now == null) {
            return null;
        }
        if (now != level) {
            entities.clear();
            broken.clear();
            level = now;
        }
        if (broken.containsKey(type)) {
            return null;
        }
        LivingEntity e = entities.get(type);
        if (e == null) {
            try {
                final Entity made = type.create(now);
                if (!(made instanceof LivingEntity living)) {
                    broken.put(type, true);
                    return null;
                }
                e = living;
                entities.put(type, e);
            } catch (RuntimeException ex) {
                markBroken(type, ex);
                return null;
            }
        }
        return e;
    }

    private static void markBroken(EntityType<?> type, RuntimeException ex) {
        broken.put(type, true);
        entities.remove(type);
        Atlas.LOGGER.warn("[atlas] cannot draw {} on the map, using its spawn egg: {}",
                EntityType.getKey(type), ex.toString());
    }
}
