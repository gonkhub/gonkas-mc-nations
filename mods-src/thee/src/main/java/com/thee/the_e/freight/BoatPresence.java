package com.thee.the_e.freight;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.caravan.presence.CaravanPorter;
import com.thee.the_e.caravan.presence.CaravanPorters;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.levelgen.Heightmap;

// Makes NPC boat trips (BoatTrips) visible: a porter in a chest boat on the water, where a player is
// near enough to see it. The caravan presence model, for water.
//
// A VIEW, NEVER THE TRUTH. The trip's clock says how far along the voyage is; this walks that
// fraction along the SURVEYED WATER PATH (WaterRoutes.path), so a boat follows the river or the
// coast rather than cutting across land the way a straight line would. Nothing here advances a
// voyage, changes cargo or decides an arrival; delete it and every boat still arrives on time.
//
// Neither the boat nor the porter is ever saved, both are invulnerable and the boat cannot be
// boarded or broken: a boat that could be broken would drop a boat item from nowhere, and NPC
// boats are not (yet) something a player can raid. A boat with nobody aboard removes itself.
final class BoatPresence {
    // trip (boat) id -> the boat entity drawn for it
    private static final Map<UUID, UUID> boats = new HashMap<>();
    @Nullable
    private static MinecraftServer owner;

    private BoatPresence() {
    }

    static void tick(MinecraftServer server, long gameTime) {
        if (owner != server) {
            boats.clear();
            owner = server;
        }
        MarketConfig.CaravanTravel config = MarketData.config().caravanTravel();
        if (gameTime % Math.max(1, config.presenceIntervalTicks()) != 0L) {
            return;
        }
        List<BoatTrips.Trip> trips = BoatTrips.get(server).trips();
        if (trips.isEmpty() && boats.isEmpty()) {
            return;
        }
        SettlementData data = SettlementData.get(server);
        FreightData freight = FreightData.get(server);
        WaterRoutes water = WaterRoutes.get(server);
        Set<UUID> wanted = new HashSet<>();
        for (BoatTrips.Trip trip : trips) {
            if (gameTime >= trip.arrives()) {
                continue;
            }
            if (show(server, data, freight, water, trip, gameTime, config.presenceRadius())) {
                wanted.add(trip.boat());
            }
        }
        boats.entrySet().removeIf(entry -> {
            if (wanted.contains(entry.getKey())) {
                return false;
            }
            Entity boat = find(server, entry.getValue());
            if (boat != null) {
                boat.getPassengers().forEach(Entity::discard);
                boat.discard();
            }
            return true;
        });
    }

    private static boolean show(MinecraftServer server, SettlementData data, FreightData freight, WaterRoutes water,
            BoatTrips.Trip trip, long gameTime, int radius) {
        Settlement origin = data.byId(trip.originId());
        Settlement destination = data.byId(trip.destinationId());
        if (origin == null || destination == null || !origin.dimension().equals(destination.dimension())) {
            return false;
        }
        ServerLevel level = server.getLevel(origin.dimension());
        List<BlockPos> path = water.path(origin.id(), destination.id());
        if (level == null || path.size() < 2) {
            return false;
        }
        double[] at = along(path, trip.progress(gameTime));
        double x = at[0];
        double z = at[1];
        if (!playerNear(level, x, z, radius) || !level.isLoaded(BlockPos.containing(x, 0, z))) {
            return false;
        }
        Double surface = surface(level, x, z);
        if (surface == null) {
            return false;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(at[3], at[2])) - 90.0F;

        UUID existing = boats.get(trip.boat());
        Entity boat = existing == null ? null : find(server, existing);
        if (boat != null && !boat.getPassengers().isEmpty()) {
            boat.setYRot(yaw);
            boat.teleportTo(x, surface, z);
            return true;
        }
        if (boat != null) {
            boat.discard();
        }

        Boat drawn = new NpcBoat(level);
        drawn.moveTo(x, surface, z, yaw, 0.0F);
        CaravanPorter porter = CaravanPorters.PORTER.get().create(level);
        if (porter == null || !level.addFreshEntity(drawn)) {
            return false;
        }
        porter.moveTo(x, surface, z, yaw, 0.0F);
        porter.describe(trip.boat(), origin.name(), destination.name());
        porter.setInvulnerable(true);
        Map<Item, Integer> cargo = new HashMap<>();
        for (Waybill waybill : freight.aboard()) {
            if (waybill.trainId().equals(trip.boat())) {
                cargo.merge(waybill.item(), waybill.count(), Integer::sum);
            }
        }
        porter.loadCargoView(cargo);
        if (!level.addFreshEntity(porter) || !porter.startRiding(drawn, true)) {
            porter.discard();
            drawn.discard();
            return false;
        }
        boats.put(trip.boat(), drawn.getUUID());
        return true;
    }

    // Position at `fraction` of the polyline's length: {x, z, dx, dz} (centre of the column, and
    // the heading of the segment it is on).
    static double[] along(List<BlockPos> path, double fraction) {
        double total = 0.0D;
        double[] lengths = new double[path.size() - 1];
        for (int i = 0; i < lengths.length; i++) {
            lengths[i] = Math.sqrt(path.get(i).distSqr(path.get(i + 1)));
            total += lengths[i];
        }
        double target = total * Math.max(0.0D, Math.min(1.0D, fraction));
        for (int i = 0; i < lengths.length; i++) {
            BlockPos a = path.get(i);
            BlockPos b = path.get(i + 1);
            if (target <= lengths[i] || i == lengths.length - 1) {
                double t = lengths[i] <= 0.0D ? 0.0D : Math.min(1.0D, target / lengths[i]);
                return new double[] {
                        a.getX() + 0.5D + (b.getX() - a.getX()) * t,
                        a.getZ() + 0.5D + (b.getZ() - a.getZ()) * t,
                        b.getX() - a.getX(), b.getZ() - a.getZ()};
            }
            target -= lengths[i];
        }
        BlockPos last = path.get(path.size() - 1);
        return new double[] {last.getX() + 0.5D, last.getZ() + 0.5D, 1.0D, 0.0D};
    }

    // The top of the water in this column (under a bridge deck if there is one), or null if dry.
    @Nullable
    private static Double surface(ServerLevel level, double x, double z) {
        int bx = BlockPos.containing(x, 0, z).getX();
        int bz = BlockPos.containing(x, 0, z).getZ();
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = top; y >= top - 16; y--) {
            if (level.getFluidState(pos.set(bx, y, bz)).is(FluidTags.WATER)
                    && !level.getFluidState(pos.set(bx, y + 1, bz)).is(FluidTags.WATER)) {
                return y + 0.9D;
            }
        }
        return null;
    }

    private static boolean playerNear(ServerLevel level, double x, double z, int radius) {
        double limit = (double) radius * (double) radius;
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - x;
            double dz = player.getZ() - z;
            if (dx * dx + dz * dz <= limit) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static Entity find(MinecraftServer server, UUID id) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(id);
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }

    // A vanilla oak chest boat on the client; on the server, one nobody can break, board, open
    // or save. Its chest stays empty: the cargo is the waybills (BoatTrips), this is a view.
    private static final class NpcBoat extends net.minecraft.world.entity.vehicle.ChestBoat {
        NpcBoat(ServerLevel level) {
            super(EntityType.CHEST_BOAT, level);
        }

        @Override
        public void openCustomInventoryScreen(Player player) {
        }

        @Override
        public boolean shouldBeSaved() {
            return false;
        }

        @Override
        public boolean hurt(DamageSource source, float amount) {
            return false;
        }

        @Override
        public InteractionResult interact(Player player, InteractionHand hand) {
            return InteractionResult.PASS;
        }

        @Override
        public void tick() {
            super.tick();
            if (!level().isClientSide() && tickCount > 40 && getPassengers().isEmpty()) {
                discard();
            }
        }
    }
}
