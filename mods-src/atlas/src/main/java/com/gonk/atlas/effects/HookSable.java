package com.gonk.atlas.effects;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

// Is an entity standing on or inside a Sable vehicle (#59)? Reached only after
// ModList.isLoaded("sable"); works on both sides (SubLevelContainer.getContainer(Level)).
final class HookSable {
    private HookSable() {
    }

    static boolean aboard(Entity e) {
        return within(e, 1.5);
    }

    // Inside a vehicle's hull (its bounding box, grown by `grow`).
    static boolean within(Entity e, double grow) {
        final SubLevelContainer container = SubLevelContainer.getContainer(e.level());
        if (container == null) {
            return false;
        }
        for (SubLevel vehicle : container.getAllSubLevels()) {
            if (vehicle == null || vehicle.isRemoved()) {
                continue;
            }
            final AABB box = vehicle.boundingBox().toMojang().inflate(grow);
            if (box.contains(e.position())) {
                return true;
            }
        }
        return false;
    }
}
