package com.thee.the_e.caravan.presence;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

// Turns in-flight Caravan records into entities a player can actually see, and takes them
// away again. The hybrid half of the caravan model.
//
// THE RECORD IS THE CLOCK. Nothing here ever advances a journey, decides an arrival or
// changes cargo: it reads progress(gameTime) off the record, works out where that is on the
// straight line between the two settlements, and makes the world agree. If this whole class
// were deleted, every caravan would still depart, travel and arrive on exactly the same
// tick - you just would not see any of them.
//
// ALONG THE SIGN PATH since #7. The caravan record carries the road it walks (the chain of
// Minecolonies colony signs between the two colonies, RoadRoute) and the porter is stood at
// progress x its length along that polyline, so it visibly walks sign to sign. Still no
// pathfinding: walking a stored polyline is a few subtractions per pass. A caravan saved
// before #7 has no route and is drawn on the straight line as before.
//
// A MOUNTED caravan shows its real horse (Mounts.show), with the porter riding it. The horse
// comes off view again when the porter does (Mounts.hide), re-saved into the record.
//
// COST. The pass runs every presence_interval_ticks and, for each in-flight caravan, does a
// squared-distance check against online players before it touches anything else. On a
// server where nobody is near a route - the common case - that is the entire cost: a
// handful of doubles per caravan per second, no chunk lookups, no entity work.
public final class CaravanPresence {
    // caravan id -> the porter standing in for it right now.
    private static final Map<UUID, UUID> porters = new HashMap<>();

    private CaravanPresence() {
    }

    // Dropped on server stop so a reload never inherits ids from the previous session.
    // The porters themselves are never saved, so there is nothing else to clean up.
    public static void reset() {
        porters.clear();
    }

    public static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        MarketConfig.CaravanTravel config = MarketData.config().caravanTravel();
        int interval = Math.max(1, config.presenceIntervalTicks());
        if (gameTime % interval != 0L) {
            return;
        }
        if (porters.isEmpty() && data.caravans().isEmpty()) {
            return;
        }

        Set<UUID> wanted = new HashSet<>();
        for (Caravan caravan : data.caravans()) {
            if (materialise(server, data, caravan, gameTime, config)) {
                wanted.add(caravan.id());
            } else if (caravan.mount().isPresent() && com.thee.the_e.caravan.Mounts.isShown(caravan.id())) {
                // Leaving view: the horse goes back into the record before the porter goes.
                com.thee.the_e.caravan.Mounts.hide(server, caravan);
            }
        }

        // Anything we are no longer showing - arrived, lost, out of range, or whose chunk
        // went away - is discarded. discard() rather than kill(): a dematerialising porter
        // is not dying, and must not drop equipment or run death handling.
        porters.entrySet().removeIf(entry -> {
            if (wanted.contains(entry.getKey())) {
                return false;
            }
            Entity entity = findEntity(server, entry.getValue());
            if (entity != null) {
                entity.discard();
            }
            return true;
        });
    }

    // Returns true if this caravan should be visible right now, and now is.
    private static boolean materialise(MinecraftServer server, SettlementData data, Caravan caravan,
            long gameTime, MarketConfig.CaravanTravel config) {
        Settlement origin = data.byId(caravan.originId());
        Settlement destination = data.byId(caravan.destinationId());
        if (origin == null || destination == null) {
            return false;
        }
        // A cross-dimension caravan has no line to walk: the two ends are not in the same
        // space. It still travels and still arrives - it is simply never visible between.
        if (!origin.dimension().equals(destination.dimension())) {
            return false;
        }
        ServerLevel level = server.getLevel(origin.dimension());
        if (level == null) {
            return false;
        }

        double[] at = where(caravan, origin, destination, gameTime);
        if (!playerNear(level, at[0], at[1], config.presenceRadius())) {
            return false;
        }
        return place(server, level, caravan, at);
    }

    // {x, z, dx, dz}: where the caravan is and which way it is heading - along its sign path,
    // or on the straight line when it has none.
    private static double[] where(Caravan caravan, Settlement origin, Settlement destination, long gameTime) {
        double progress = caravan.progress(gameTime);
        if (caravan.route().size() >= 2) {
            return com.thee.the_e.caravan.RoadRoute.pointAt(caravan.route(), progress);
        }
        BlockPos from = origin.center();
        BlockPos to = destination.center();
        return new double[] {
                from.getX() + (to.getX() - from.getX()) * progress,
                from.getZ() + (to.getZ() - from.getZ()) * progress,
                to.getX() - from.getX(), to.getZ() - from.getZ()};
    }

    // Stands the porter for `caravan` on the ground at (x, z), creating it if need be.
    // Split out of materialise() so the caravan-walls scenario can drive the real placement
    // on a console with no player near; nothing else about it differs.
    private static boolean place(MinecraftServer server, ServerLevel level, Caravan caravan, double[] at) {
        double x = at[0];
        double z = at[1];
        float yaw = (float) Math.toDegrees(Math.atan2(at[3], at[2])) - 90.0F;
        BlockPos ground = BlockPos.containing(x, 0.0D, z);
        if (!level.isLoaded(ground)) {
            return false;
        }
        UUID existing = porters.get(caravan.id());
        Entity entity = existing == null ? null : findEntity(server, existing);
        if (existing != null && entity == null) {
            porters.remove(caravan.id());
        }

        // A mounted caravan stands its HORSE on the ground and the porter rides it, so the spot
        // has to fit the horse, which is wider and taller than the porter.
        final boolean mounted = caravan.mount().isPresent();
        final EntityDimensions size = mounted
                ? net.minecraft.world.entity.EntityType.HORSE.getDimensions()
                : CaravanPorters.PORTER.get().getDimensions();
        Vec3 spot = standingSpot(level, x, z, size);
        if (spot == null) {
            // Nowhere on this column the porter fits. Leave an existing porter where it
            // last stood safely rather than force it into the blocks; the next pass is a
            // couple of blocks further on and almost always clear. Do not spawn a new one.
            return entity != null;
        }

        if (entity != null) {
            if (mounted) {
                return ride(level, caravan, entity, spot, yaw);
            }
            if (entity.isPassenger()) {
                entity.stopRiding();
            }
            entity.teleportTo(spot.x, spot.y, spot.z);
            return true;
        }

        CaravanPorter porter = CaravanPorters.PORTER.get().create(level);
        if (porter == null) {
            return false;
        }
        double y = spot.y;
        x = spot.x;
        z = spot.z;
        porter.moveTo(x, y, z, yaw, 0.0F);
        porter.describe(caravan.id(), name(server, caravan.originId()), name(server, caravan.destinationId()));
        porter.loadCargoView(caravan.cargo());
        if (!level.addFreshEntity(porter)) {
            return false;
        }
        porters.put(caravan.id(), porter.getUUID());
        theE.LOGGER.debug("[{}] caravan {} materialised at {} {} {}",
                theE.MODID, caravan.id(), (int) x, (int) y, (int) z);
        if (mounted) {
            ride(level, caravan, porter, spot, yaw);
        }
        return true;
    }

    // Puts the caravan's horse on view at `spot` (or moves it there) with the porter on its
    // back. If the horse cannot be shown the porter simply walks; the record still says mounted
    // and the clock is unchanged.
    private static boolean ride(ServerLevel level, Caravan caravan, Entity porter, Vec3 spot, float yaw) {
        final net.minecraft.world.entity.animal.horse.AbstractHorse horse =
                com.thee.the_e.caravan.Mounts.show(level, caravan, spot.x, spot.y, spot.z, yaw);
        if (horse == null) {
            if (porter.isPassenger()) {
                porter.stopRiding();
            }
            porter.teleportTo(spot.x, spot.y, spot.z);
            return true;
        }
        horse.teleportTo(spot.x, spot.y, spot.z);
        horse.setYRot(yaw);
        horse.setYHeadRot(yaw);
        if (porter.getVehicle() != horse) {
            porter.stopRiding();
            porter.startRiding(horse, true);
        }
        return true;
    }

    private static String name(MinecraftServer server, UUID settlementId) {
        final Settlement settlement = SettlementData.get(server).byId(settlementId);
        return settlement == null ? "?" : settlement.name();
    }

    // Where on the column under (x, z) the porter can actually stand, or null if nowhere.
    //
    // THE SUFFOCATION BUG, and why it was not about health. Up to 1.46.0 the porter was
    // stood at exactly (x, z) at the height of the ONE column whose block contains that
    // point. But the porter is 0.6 wide, and vanilla's Entity.isInWall tests a 0.48-wide
    // box at eye height. Whenever (x, z) was within 0.3 of a column edge, the body and that
    // eye box hung over the NEIGHBOURING column, whose height nobody had asked about. If
    // that neighbour was a wall, a house or a hillside, the porter's face was inside it and
    // LivingEntity.baseTick took 1 IN_WALL damage per tick until the next pass moved it.
    //
    // It was not occasional. Settlement centres are block positions, so a route along
    // either axis has a whole-number coordinate on the other, and that is EXACTLY a column
    // edge: the porter straddled two columns for the whole walk. Any wall or building
    // beside the road on the low side was a guaranteed hit at every pass that passed it.
    // A straight diagonal road crosses a column edge every block, so it hit corners too.
    //
    // THE FIX: choose the spot, do not assume it.
    //   1. Pull (x, z) in just far enough that the box sits inside the one column it
    //      centres on. At most 0.31 of a block. Invisible on a route measured in hundreds,
    //      and it means the heightmap we read is the only one that matters.
    //   2. Stand it on that column's ground (MOTION_BLOCKING_NO_LEAVES, as before, so a
    //      porter walks under trees, not over them).
    //   3. ASK THE WORLD: level.noCollision on the full box. Collision is stricter than
    //      suffocation, which only counts blocks whose collision shape overlaps the eye box,
    //      so a box that collides with nothing cannot be in a wall. If it does collide (a
    //      low leaf canopy, an overhang, a partial block the heightmap does not see), step
    //      up a block at a time, then try the canopy top.
    //   4. If none fits, return null and the caller leaves the porter where it last stood
    //      safely. Never place it into blocks.
    //
    // SPEED DOES NOT CHANGE ANY OF THIS. Each pass validates its own spot from scratch, so
    // a porter covering 2.5 blocks a pass instead of 1 cannot cut a corner into a wall on
    // the server. The client's 3-tick lerp between spots may visually skim a corner, but
    // that is drawing only. Nothing is damaged where it is drawn.
    @Nullable
    static Vec3 standingSpot(ServerLevel level, double x, double z, EntityDimensions size) {
        // A hair over half-width, so the box never sits exactly on a block face.
        double half = size.width() / 2.0D + 0.01D;
        int columnX = Mth.floor(x);
        int columnZ = Mth.floor(z);
        double sx = Mth.clamp(x, columnX + half, columnX + 1.0D - half);
        double sz = Mth.clamp(z, columnZ + half, columnZ + 1.0D - half);

        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, columnX, columnZ);
        for (int lift = 0; lift <= STAND_LIFT_LIMIT; lift++) {
            if (fits(level, size, sx, ground + lift, sz)) {
                return new Vec3(sx, ground + lift, sz);
            }
        }
        int canopy = level.getHeight(Heightmap.Types.MOTION_BLOCKING, columnX, columnZ);
        if (canopy > ground + STAND_LIFT_LIMIT && fits(level, size, sx, canopy, sz)) {
            return new Vec3(sx, canopy, sz);
        }
        return null;
    }

    // How far above the heightmap standingSpot will look before giving up on the ground.
    // Two blocks covers a slab, a fence-topped wall or a low leaf; anything taller is a
    // structure the porter should not be standing in.
    private static final int STAND_LIFT_LIMIT = 2;

    private static boolean fits(ServerLevel level, EntityDimensions size, double x, double y, double z) {
        AABB box = size.makeBoundingBox(x, y, z);
        return level.noCollision(box);
    }

    // ---- test hooks ----------------------------------------------------------------------
    //
    // For the `caravan-walls` scenario only. On a dedicated console there is no player, so
    // materialise() would never show anything. These run the SAME place() path (spot
    // selection, teleport, spawn) for one named caravan at a chosen moment of its journey.
    // They skip only the player-distance pre-filter. They touch no other caravan, so running
    // the suite on a live server cannot move anybody else's porter.

    @Nullable
    public static Entity placeForTest(MinecraftServer server, SettlementData data, Caravan caravan, long gameTime) {
        Settlement origin = data.byId(caravan.originId());
        Settlement destination = data.byId(caravan.destinationId());
        if (origin == null || destination == null) {
            return null;
        }
        ServerLevel level = server.getLevel(origin.dimension());
        if (level == null) {
            return null;
        }
        if (!place(server, level, caravan, where(caravan, origin, destination, gameTime))) {
            return null;
        }
        UUID entityId = porters.get(caravan.id());
        return entityId == null ? null : findEntity(server, entityId);
    }

    public static void removeForTest(MinecraftServer server, UUID caravanId) {
        for (Caravan caravan : SettlementData.get(server).caravans()) {
            if (caravan.id().equals(caravanId)) {
                com.thee.the_e.caravan.Mounts.hide(server, caravan);
            }
        }
        UUID entityId = porters.remove(caravanId);
        if (entityId != null) {
            Entity entity = findEntity(server, entityId);
            if (entity != null) {
                entity.discard();
            }
        }
    }

    // Cheap pre-filter: is anybody close enough for this to be worth doing? Horizontal
    // distance only - a player in a deep mine directly below a route will not see a porter
    // on the surface, but the chunk IS loaded and the cost of being wrong is one entity, so
    // the simpler test wins.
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
    private static Entity findEntity(MinecraftServer server, UUID entityId) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(entityId);
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }

    // A porter was killed while materialised.
    //
    // THE CARGO IS DROPPED, NOT DELETED. It was real goods a settlement really shipped, and
    // a player who fought for it has it - that is banditry, and banditry moves goods rather
    // than destroying them. Conservation holds exactly: the record is removed in the same
    // breath, so the cargo exists in precisely one place before and after.
    //
    // loseInTransit returning false means something else already resolved this caravan this
    // tick; dropping anyway would be the one path that could duplicate cargo, so it does not.
    static void porterKilled(CaravanPorter porter, UUID caravanId) {
        MinecraftServer server = porter.level().getServer();
        if (server == null) {
            return;
        }
        porters.remove(caravanId);
        if (!CaravanService.loseInTransit(server, caravanId, "the caravan was attacked")) {
            return;
        }
        for (ItemStack stack : porter.cargoView()) {
            if (!stack.isEmpty()) {
                porter.spawnAtLocation(stack);
            }
        }
    }
}
