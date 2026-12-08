package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.joml.Vector3d;

import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.neoforge.event.ForgeSablePrePhysicsTickEvent;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;

// The Sable half of ShipSeas (#60); reached only after ModList.isLoaded("sable"). Every half second
// on the server thread survey() decides, for each vehicle, how rough the water it rides is (world
// lookups stay off the physics step); every physics step the drag and swell are added to the
// vehicle's velocity. Velocity, not force, so a heavy hull and a light raft lose the same share of
// their speed. API checked with javap against sable-neoforge-1.21.1-2.0.6.
final class ShipSeasSable {
    // Strength of the sea under each vehicle riding the surface (absent when calm or not riding);
    // the swell is already scaled for the vehicle's width.
    private record Ride(double drag, double rock, double phase) {
    }

    private static final Map<UUID, Ride> RIDES = new ConcurrentHashMap<>();
    private static final Map<UUID, String> SEEN = new ConcurrentHashMap<>();
    // OCEAN CURRENTS (#101): the flow under each vehicle whose hull is in the water, in blocks a
    // second. Water that moves drags a hull along with it: Sable's own water drag takes a share of
    // a hull's speed every second (PULL, measured on a raft), which is the drag of still water, so
    // the same share of the current's speed is added back. A ship adrift settles at the current's
    // speed, and one under way goes that much faster with it or slower against it.
    private static final Map<UUID, double[]> FLOWS = new ConcurrentHashMap<>();
    private static final double PULL = 1.9;

    private ShipSeasSable() {
    }

    static void register() {
        NeoForge.EVENT_BUS.addListener(ShipSeasSable::onPrePhysics);
    }

    static void survey(ServerLevel level) {
        final ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        RIDES.clear();
        SEEN.clear();
        FLOWS.clear();
        if (container == null) {
            return;
        }
        for (ServerSubLevel vehicle : container.getAllSubLevels()) {
            if (vehicle == null || vehicle.isRemoved()) {
                continue;
            }
            final BoundingBox3dc box = vehicle.boundingBox();
            final int x = Mth.floor((box.minX() + box.maxX()) / 2);
            final int z = Mth.floor((box.minZ() + box.maxZ()) / 2);
            final boolean riding = riding(level, x, Mth.floor(box.minY()), Mth.floor(box.maxY()), z);
            final double strength = riding ? ShipSeas.strength(level, x, z) : 0;
            final double width = Math.max(box.maxX() - box.minX(), box.maxZ() - box.minZ());
            if (strength != 0) {
                final double rock = ShipSeas.ROCK * Math.max(0, strength) / Math.max(1, width / 6);
                RIDES.put(vehicle.getUniqueId(), new Ride(ShipSeas.DRAG * strength, rock,
                        (vehicle.getUniqueId().getLeastSignificantBits() & 1023) / 1023.0 * Math.PI * 2));
            }
            double[] flow = null;
            final BlockPos keel = new BlockPos(x, Mth.floor(box.minY()), z);
            if (level.isLoaded(keel) && level.getFluidState(keel).is(FluidTags.WATER)
                    && Mth.floor(box.minY()) <= level.getSeaLevel()) {
                flow = com.gonk.atlas.server.CurrentField.at(x, z);
                if (flow != null && (flow[0] != 0 || flow[1] != 0)) {
                    FLOWS.put(vehicle.getUniqueId(), flow);
                }
            }
            SEEN.put(vehicle.getUniqueId(), String.format("at %d %d %d, %s, sea %.1f, current %.2f m/s", x,
                    Mth.floor(box.minY()), z, riding ? "riding the surface" : "not on the surface", strength,
                    flow == null ? 0 : Math.hypot(flow[0], flow[1])));
        }
    }

    // The hull's bottom sits in water and its top (or the block above it) is out of it: on the
    // surface, not sunk beneath it and not flying over it. Sable leaves the world's water in place
    // under a hull, so the column reads as the open sea would.
    private static boolean riding(ServerLevel level, int x, int bottom, int top, int z) {
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(x, bottom, z);
        if (!level.isLoaded(at) || !level.getFluidState(at).is(FluidTags.WATER)) {
            return false;
        }
        for (int y = bottom + 1; y <= top + 1; y++) {
            if (!level.getFluidState(at.setY(y)).is(FluidTags.WATER)) {
                return true;
            }
        }
        return false;
    }

    private static void onPrePhysics(ForgeSablePrePhysicsTickEvent e) {
        if (RIDES.isEmpty() && FLOWS.isEmpty()) {
            return;
        }
        final SubLevelPhysicsSystem system = e.getPhysicsSystem();
        final ServerLevel level = system.getLevel();
        if (level.dimension() != Level.OVERWORLD) {
            return;
        }
        final ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }
        final double dt = e.getTimeStep();
        // Seconds, smooth across physics sub-steps.
        final double t = (level.getGameTime() + system.getPartialPhysicsTick()) / 20.0;
        final Vector3d v = new Vector3d();
        for (ServerSubLevel vehicle : container.getAllSubLevels()) {
            if (vehicle == null || vehicle.isRemoved()) {
                continue;
            }
            final Ride ride = RIDES.get(vehicle.getUniqueId());
            final double[] flow = FLOWS.get(vehicle.getUniqueId());
            if (ride == null && flow == null) {
                continue;
            }
            final RigidBodyHandle body = system.getPhysicsHandle(vehicle);
            if (body == null || !body.isValid()) {
                continue;
            }
            if (flow != null) {
                final double pull = Math.min(1, PULL * dt);
                body.addLinearAndAngularVelocity(new Vector3d(flow[0] * pull, 0, flow[1] * pull), new Vector3d());
            }
            if (ride == null) {
                continue;
            }
            body.getLinearVelocity(v);
            final double k = Math.min(1, ride.drag() * dt);
            final Vector3d dv = new Vector3d(-v.x * k, 0, -v.z * k);
            // Two swells of different periods across each other, so the motion never settles
            // into a plain see-saw.
            final double roll = ride.rock() * Math.sin(t * Math.PI * 2 / 6.0 + ride.phase());
            final double pitch = ride.rock() * 0.6 * Math.sin(t * Math.PI * 2 / 8.5 + ride.phase() * 1.7);
            body.addLinearAndAngularVelocity(dv, new Vector3d(pitch * dt, 0, roll * dt));
        }
    }

    static List<String> report(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        final ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return out;
        }
        final SubLevelPhysicsSystem system = SubLevelPhysicsSystem.get(level);
        for (ServerSubLevel vehicle : container.getAllSubLevels()) {
            if (vehicle == null || vehicle.isRemoved()) {
                continue;
            }
            final Vector3d v = new Vector3d();
            final RigidBodyHandle body = system == null ? null : system.getPhysicsHandle(vehicle);
            if (body != null && body.isValid()) {
                body.getLinearVelocity(v);
            }
            final Vector3d up = vehicle.logicalPose().transformNormal(new Vector3d(0, 1, 0));
            final double tilt = Math.toDegrees(Math.acos(Mth.clamp(up.y / up.length(), -1, 1)));
            out.add(String.format("%s %s, speed %.2f m/s, tilt %.1f deg",
                    vehicle.getUniqueId(),
                    SEEN.getOrDefault(vehicle.getUniqueId(), "not surveyed"), Math.hypot(v.x, v.z), tilt));
        }
        return out;
    }
}
