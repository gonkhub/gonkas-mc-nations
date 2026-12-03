package com.gonk.atlas.effects;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

// Fishing from a moving ship (#59). A bobber stays where it landed, so on a ship under way the
// line runs out and breaks within seconds (vanilla at 32 blocks, Tide at 64). While the angler is
// aboard something - a Create Aeronautics / Deep Seas vehicle, or a boat - the bobber is carried
// along by however far the angler moved sideways this tick, and keeps its place beside the hull.
// Walking on land leaves it alone, as vanilla does. Called at the head of both hooks' tick, on
// both sides, so the client's own bobber agrees with the server's.
public final class HookFollow {
    private HookFollow() {
    }

    // Returns the owner position to remember for next tick.
    public static Vec3 follow(Projectile hook, Entity owner, Vec3 last) {
        if (owner == null) {
            return null;
        }
        final Vec3 now = owner.position();
        if (last == null || !aboard(owner)) {
            return now;
        }
        final double dx = now.x - last.x;
        final double dz = now.z - last.z;
        final double sq = dx * dx + dz * dz;
        // Below a few hundredths is standing still; above 10 a tick is a teleport, not sailing.
        if (sq > 0.0004 && sq < 100) {
            final Vec3 to = hook.position().add(dx, 0, dz);
            if (hook.level().noCollision(hook, hook.getBoundingBox().move(dx, 0, dz))) {
                hook.setPos(to.x, to.y, to.z);
                hook.xo += dx;
                hook.zo += dz;
            }
        }
        return now;
    }

    // Aboard a boat, a minecart or a Sable vehicle (standing on its deck or inside it).
    public static boolean aboard(Entity owner) {
        if (owner.getVehicle() != null) {
            return true;
        }
        return ModList.get().isLoaded("sable") && HookSable.aboard(owner);
    }
}
