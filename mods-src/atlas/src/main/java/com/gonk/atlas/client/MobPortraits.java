package com.gonk.atlas.client;

import java.util.HashMap;
import java.util.Map;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import com.gonk.atlas.Atlas;
import com.mojang.blaze3d.vertex.PoseStack;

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
// broken for the rest of the session and the tab falls back to its spawn egg.
//
// NO SCISSOR. Up to atlas 1.39.0 this went through InventoryScreen's FollowsAngle helper, which
// clips to its box with a scissor - and a scissor is in screen pixels while the card is drawn
// scaled (RegionTab shrinks it to fit the screen, which at GUI scale 3-4 is most screens). The
// clip landed beside the box, so most portraits came out as empty squares with a working
// tooltip. 1.39.0 tried drawing at the box's screen position instead; this drops the clip
// altogether and draws in the card's own transform, so there is nothing left to land wrong.
// The mob is fitted to its box by its bounding box, which is what the clip was guarding.
final class MobPortraits {
    private static final Map<EntityType<?>, LivingEntity> entities = new HashMap<>();
    private static final Map<EntityType<?>, Boolean> broken = new HashMap<>();
    private static ClientLevel level;

    private MobPortraits() {
    }

    // Draws the mob centred in the box and returns true, or returns false having drawn nothing.
    // A hovered portrait turns slowly, so a mob seen side-on can be looked at.
    static boolean draw(GuiGraphics gg, EntityType<?> type, int x, int y, int size, boolean hovered) {
        final LivingEntity e = entity(type);
        if (e == null) {
            return false;
        }
        // Fit the larger of height and width to ~80% of the box, capped so small mobs
        // (silverfish, bees) do not fill it edge to edge.
        final float extent = Math.max(e.getBbHeight(), e.getBbWidth());
        final float scale = Math.max(1f, Math.min(size * 0.8f / Math.max(extent, 0.1f), size * 0.9f));
        final float yaw = hovered ? (System.currentTimeMillis() % 6000L) / 6000f * 360f : 22f;

        final float bodyRot = e.yBodyRot;
        final float yRot = e.getYRot();
        final float xRot = e.getXRot();
        final float headO = e.yHeadRotO;
        final float head = e.yHeadRot;
        e.yBodyRot = 180f + yaw;
        e.setYRot(180f + yaw);
        e.setXRot(0f);
        e.yHeadRot = e.getYRot();
        e.yHeadRotO = e.getYRot();
        final float mobScale = e.getScale();
        final Quaternionf pose = new Quaternionf().rotateZ((float) Math.PI);
        final Quaternionf camera = new Quaternionf().rotateX(-4f * (float) (Math.PI / 180.0));
        pose.mul(camera);
        // The mob's middle at the box's middle.
        final Vector3f middle = new Vector3f(0f, e.getBbHeight() / 2f, 0f);
        final PoseStack.Pose mine = gg.pose().last();
        try {
            InventoryScreen.renderEntityInInventory(gg, x + size / 2f, y + size / 2f, scale / mobScale, middle,
                    pose, camera, e);
            return true;
        } catch (RuntimeException ex) {
            // A renderer that threw part way left its pose pushed.
            while (gg.pose().last() != mine && !gg.pose().clear()) {
                gg.pose().popPose();
            }
            markBroken(type, ex);
            return false;
        } finally {
            e.yBodyRot = bodyRot;
            e.setYRot(yRot);
            e.setXRot(xRot);
            e.yHeadRotO = headO;
            e.yHeadRot = head;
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
