package com.gonk.atlas.client;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.ClientAtlas;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;

// What a player sees and feels of an ocean current (#101).
//
// SEEN: flecks of foam on the surface, drifting the way the current runs at the speed it runs,
// thick in the middle of a current and thinning to nothing at its edges. Each is laid as a short
// line of three along the flow, so even a glance shows the direction. Under water the same flecks
// drift at the swimmer's or submarine's own depth. All of it is this client's own particles: the
// server sends nothing and spends nothing.
//
// FELT: a vanilla boat is driven by the player's own client, so the current's push on it is added
// here. (Ships built with Create are pushed by the server: effects/ShipSeasSable.)
public final class CurrentsClient {
    // Blocks around the camera that foam is laid in, and tries a tick.
    private static final double REACH = 44;
    private static final int TRIES = 16;

    private CurrentsClient() {
    }

    public static void onProviders(RegisterParticleProvidersEvent e) {
        e.registerSpriteSet(Atlas.CURRENT_FOAM.get(),
                sprites -> (type, level, x, y, z, vx, vy, vz) -> new Foam(level, x, y, z, vx, vz, sprites));
    }

    public static void onTick(ClientTickEvent.Post e) {
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || mc.player == null || mc.isPaused() || level.dimension() != Level.OVERWORLD) {
            return;
        }
        final Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        final int sea = level.getSeaLevel();
        if (cam.y > sea + 140) {
            return;
        }
        // Asks for the tile under the camera; nothing more until it has come.
        if (ClientAtlas.flow(cam.x, cam.z, true) == null) {
            return;
        }
        final double speed = ClientAtlas.flowSpeed();
        if (speed <= 0) {
            return;
        }
        push(mc, sea, speed);
        final RandomSource r = level.random;
        final boolean under = level.getFluidState(BlockPos.containing(cam)).is(FluidTags.WATER);
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int n = 0; n < TRIES; n++) {
            final double x = cam.x + (r.nextDouble() * 2 - 1) * REACH;
            final double z = cam.z + (r.nextDouble() * 2 - 1) * REACH;
            final double[] f = ClientAtlas.flow(x, z, true);
            if (f == null) {
                continue;
            }
            final double strength = Math.hypot(f[0], f[1]);
            if (strength < 0.1 || r.nextDouble() > strength) {
                continue;
            }
            double y;
            if (under && n % 2 == 0) {
                // At the diver's depth, give or take, where that is open water.
                y = cam.y + (r.nextDouble() * 2 - 1) * 7;
                if (y > sea - 1.5 || !level.getFluidState(at.set(Math.floor(x), Math.floor(y), Math.floor(z)))
                        .is(FluidTags.WATER)) {
                    continue;
                }
            } else {
                // On the surface: sea-level water with nothing wet above it.
                at.set(Math.floor(x), sea - 1, Math.floor(z));
                if (!level.getFluidState(at).is(FluidTags.WATER) || !level.getFluidState(at.above()).isEmpty()) {
                    continue;
                }
                y = sea - 1 + 0.93;
            }
            final double vx = f[0] * speed / 20;
            final double vz = f[1] * speed / 20;
            for (int q = 0; q < 3; q++) {
                level.addParticle(Atlas.CURRENT_FOAM.get(), x - f[0] / strength * q * 0.5, y,
                        z - f[1] / strength * q * 0.5, vx, 0, vz);
            }
        }
    }

    // A boat in still water loses a tenth of its speed every tick, so a tenth of the current's
    // speed added every tick settles a drifting boat at exactly the current's speed.
    private static void push(Minecraft mc, int sea, double speed) {
        if (!(mc.player.getVehicle() instanceof Boat boat) || !boat.isControlledByLocalInstance()
                || !boat.isInWater() || Math.abs(boat.getY() - (sea - 1)) > 1.5) {
            return;
        }
        final double[] f = ClientAtlas.flow(boat.getX(), boat.getZ(), true);
        if (f == null || (f[0] == 0 && f[1] == 0)) {
            return;
        }
        boat.setDeltaMovement(boat.getDeltaMovement().add(f[0] * speed / 20 * 0.1, 0, f[1] * speed / 20 * 0.1));
    }

    private static final class Foam extends TextureSheetParticle {
        Foam(ClientLevel level, double x, double y, double z, double vx, double vz, SpriteSet sprites) {
            super(level, x, y, z);
            this.xd = vx;
            this.yd = 0;
            this.zd = vz;
            this.gravity = 0;
            this.friction = 1;
            this.hasPhysics = false;
            this.lifetime = 50 + this.random.nextInt(40);
            this.quadSize = 0.09f + this.random.nextFloat() * 0.09f;
            this.alpha = 0;
            this.pickSprite(sprites);
        }

        @Override
        public void tick() {
            this.xo = this.x;
            this.yo = this.y;
            this.zo = this.z;
            if (this.age++ >= this.lifetime) {
                this.remove();
                return;
            }
            this.x += this.xd;
            this.z += this.zd;
            this.setBoundingBox(this.getBoundingBox().move(this.xd, 0, this.zd));
            // Fades in over half a second and out over the last second; gone if it runs aground.
            final float in = Math.min(1f, this.age / 10f);
            final float out = Math.min(1f, (this.lifetime - this.age) / 20f);
            this.alpha = 0.75f * in * out;
            if ((this.age & 7) == 0 && !this.level.getFluidState(BlockPos.containing(this.x, this.y - 0.2, this.z))
                    .is(FluidTags.WATER)) {
                this.remove();
            }
        }

        @Override
        public ParticleRenderType getRenderType() {
            return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
        }
    }
}
