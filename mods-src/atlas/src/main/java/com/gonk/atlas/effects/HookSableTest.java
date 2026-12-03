package com.gonk.atlas.effects;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

// Selftest helper (#59): the centre of a loaded Sable vehicle sitting under more than crush depth
// of water, or null. Reached only after ModList.isLoaded("sable").
final class HookSableTest {
    private HookSableTest() {
    }

    static BlockPos sunkenHull(ServerLevel level) {
        final SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return null;
        }
        for (SubLevel vehicle : container.getAllSubLevels()) {
            if (vehicle == null || vehicle.isRemoved()) {
                continue;
            }
            final BlockPos c = BlockPos.containing(vehicle.boundingBox().toMojang().getCenter());
            if (Pressure.waterAbove(level, c) > Pressure.CRUSH_DEPTH) {
                return c;
            }
        }
        return null;
    }
}
