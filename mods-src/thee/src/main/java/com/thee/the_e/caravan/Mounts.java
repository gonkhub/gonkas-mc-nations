package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.AABB;

// Caravan mounts: real horses from a colony's Stable (#7).
//
// THE RULE (the user's, replacing the 1.29.0 "saddle on the station shelf" rule):
//   - When a caravan stages, a tamed, saddled horse standing in one of the origin colony's
//     Minecolonies Stables is set aside for it, and its storage raises how much the trade may
//     carry. When the caravan departs the horse is physically taken: saved into the caravan
//     record and removed from the world.
//   - The trip takes as long as that horse needs to cover the sign path at its own speed.
//   - It comes home with the return caravan, which always runs now, cargo or not.
//   - If it dies on the road it is dead (Icy's Better Horses lets its owner re-summon it).
//
// ONLY A LOADED STABLE HAS HORSES. Horses are entities, and an unloaded chunk's entities do not
// exist to be found. A colony nobody is near ships on foot; that is the honest consequence of a
// physical horse, and the same rule every other physical thing in the world follows.
//
// WHILE ON THE ROAD the record is the horse. When a player is close enough to see the caravan,
// CaravanPresence puts the real horse back into the world under the porter (show), tagged and
// with its AI off, and takes it out again afterwards (hide), re-saving it so a wound it took in
// view is kept. A tagged horse found in the world with no caravan showing it - a chunk saved
// with it inside before a restart - is a stale copy and is removed on sight (onJoin). Players
// cannot ride, lead or open a horse that is carrying a caravan (onInteract).
public final class Mounts {
    // Entity tag marking a horse that is currently a caravan's mount on view.
    public static final String TAG = "thee_caravan_mount";

    // Vanilla AbstractHorse movement-speed attribute -> blocks per second. A horse at the
    // vanilla maximum (0.3375) runs ~14.2 blocks/s, the figure the wiki and every horse-stat
    // mod quote; 42.16 is that ratio.
    private static final double SPEED_TO_BLOCKS_PER_SECOND = 42.16D;

    // A slot of horse or cart storage carries one stack of whatever the trade moves.
    private static final int ITEMS_PER_SLOT = 64;

    // caravan id -> entity id of the horse on view for it, this session only.
    private static final Map<UUID, UUID> SHOWN = new HashMap<>();

    private Mounts() {
    }

    // Icy's Better Horses present? Asked here, never inside IcyHorses (see its header).
    static boolean icyLoaded() {
        return net.neoforged.fml.ModList.get() != null
                && net.neoforged.fml.ModList.get().isLoaded("icys_better_horses");
    }

    public static void reset() {
        SHOWN.clear();
    }

    // ---- choosing and taking a horse ----------------------------------------------------

    // Every horse that could carry a caravan from `settlement` right now: tamed, saddled,
    // alive, standing inside one of its colony's built Stables, nobody riding or leading it,
    // and not already set aside for another staged caravan.
    //
    // Minecolonies' own cavalry horses are left alone: they belong to the colony's guards.
    public static List<AbstractHorse> candidates(MinecraftServer server, SettlementData data,
            Settlement settlement, Set<UUID> reserved) {
        final var ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return List.of();
        }
        final List<AABB> stables = ColonyIntegration.stableAreas(
                new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
        if (stables.isEmpty()) {
            return List.of();
        }
        final ServerLevel level = server.getLevel(ledger.dimension());
        if (level == null) {
            return List.of();
        }
        final List<AbstractHorse> out = new ArrayList<>();
        for (AABB area : stables) {
            if (!level.hasChunksAt(BlockPos.containing(area.minX, area.minY, area.minZ),
                    BlockPos.containing(area.maxX - 1, area.maxY - 1, area.maxZ - 1))) {
                continue;
            }
            for (AbstractHorse horse : level.getEntitiesOfClass(AbstractHorse.class, area)) {
                if (eligible(horse) && !reserved.contains(horse.getUUID()) && !out.contains(horse)) {
                    out.add(horse);
                }
            }
        }
        return out;
    }

    private static boolean eligible(AbstractHorse horse) {
        if (!horse.isAlive() || !horse.isTamed() || !horse.isSaddled() || horse.isBaby()) {
            return false;
        }
        if (horse.isVehicle() || horse.isPassenger() || horse.isLeashed() || horse.getTags().contains(TAG)) {
            return false;
        }
        final var key = EntityType.getKey(horse.getType());
        return !"minecolonies".equals(key.getNamespace());
    }

    // The horse a caravan from here would take: most room first, then fastest. Null for none.
    @Nullable
    public static AbstractHorse best(MinecraftServer server, SettlementData data, Settlement settlement,
            Set<UUID> reserved) {
        AbstractHorse best = null;
        for (AbstractHorse horse : candidates(server, data, settlement, reserved)) {
            if (best == null || capacityOf(horse) > capacityOf(best)
                    || (capacityOf(horse) == capacityOf(best) && speedOf(horse) > speedOf(best))) {
                best = horse;
            }
        }
        return best;
    }

    // Blocks per second at this horse's own movement speed (breed, bond and every modifier
    // Icy's or anything else puts on the attribute included).
    public static double speedOf(AbstractHorse horse) {
        return horse.getAttributeValue(Attributes.MOVEMENT_SPEED) * SPEED_TO_BLOCKS_PER_SECOND;
    }

    // How many items this horse can add to a trade: one stack per empty storage slot - the
    // vanilla horse inventory past the saddle (a donkey's or mule's chest) plus Icy's chest gear
    // and cart chest.
    public static int capacityOf(AbstractHorse horse) {
        int free = 0;
        // Vanilla's own slot addressing, so no protected field is touched: AbstractHorse.getSlot
        // maps 500 + i to inventory slot i + 1 (slot 0 is the saddle, addressed as 400) and
        // answers SlotAccess.NULL past the end of the inventory.
        for (int i = 0; i < 64; i++) {
            final SlotAccess slot = horse.getSlot(500 + i);
            if (slot == SlotAccess.NULL) {
                break;
            }
            if (slot.get().isEmpty()) {
                free++;
            }
        }
        if (icyLoaded()) {
            free += IcyHorses.freeSlots(horse);
        }
        return free * ITEMS_PER_SLOT;
    }

    // The horse set aside for a staged job, still standing in its Stable. Null when it has
    // gone: wandered off, been ridden away, died, or its chunk unloaded.
    @Nullable
    public static AbstractHorse find(MinecraftServer server, Settlement settlement, UUID horseId) {
        final ServerLevel level = server.getLevel(settlement.dimension());
        if (level == null) {
            return null;
        }
        final Entity entity = level.getEntity(horseId);
        return entity instanceof AbstractHorse horse && eligible(horse) ? horse : null;
    }

    // Takes the horse out of the world and into a Mount record. Null if it cannot be saved.
    @Nullable
    public static Mount take(AbstractHorse horse) {
        final double speed = speedOf(horse);
        final int capacity = capacityOf(horse);
        final CompoundTag tag = new CompoundTag();
        if (!horse.saveAsPassenger(tag)) {
            return null;
        }
        final String name = horse.getName().getString();
        final BlockPos home = horse.blockPosition();
        // Save first, remove second: Icy's cart rig drops the cart chest if it sees its cart go
        // while the horse is still in the world, so the horse goes before the cart does.
        horse.discard();
        if (icyLoaded()) {
            IcyHorses.discardCart(horse);
        }
        return new Mount(tag, home, speed, capacity, name);
    }

    // ---- bringing it home -----------------------------------------------------------------

    // Back where it was taken from. If that spot is not loaded right now the horse waits in the
    // stable-returns list and walks in the next time somebody loads it.
    public static void stable(MinecraftServer server, ResourceKey<Level> dimension, Mount mount) {
        final ServerLevel level = server.getLevel(dimension);
        if (level != null && level.isLoaded(mount.home()) && spawnHome(level, mount)) {
            return;
        }
        Returns.get(server).add(dimension, mount);
    }

    private static boolean spawnHome(ServerLevel level, Mount mount) {
        final CompoundTag tag = mount.horse().copy();
        final Entity entity = EntityType.loadEntityRecursive(tag, level, loaded -> {
            loaded.moveTo(mount.home().getX() + 0.5D, mount.home().getY(), mount.home().getZ() + 0.5D,
                    loaded.getYRot(), loaded.getXRot());
            return loaded;
        });
        if (entity == null) {
            theE.LOGGER.warn("[{}] could not restore caravan mount {}; its saved data did not load",
                    theE.MODID, mount.name());
            return true; // unrecoverable either way; do not queue it forever
        }
        free(entity);
        // A copy of this horse is somehow already in the world: never make a second one.
        if (level.getEntity(entity.getUUID()) != null) {
            return true;
        }
        return level.addFreshEntity(entity);
    }

    // Every 5 s: horses waiting for their home to be loaded.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % 100L != 0L) {
            return;
        }
        final Returns returns = Returns.get(server);
        if (returns.waiting.isEmpty()) {
            return;
        }
        returns.waiting.removeIf(entry -> {
            final ServerLevel level = server.getLevel(entry.dimension());
            return level != null && level.isLoaded(entry.mount().home()) && spawnHome(level, entry.mount());
        });
        returns.setDirty();
    }

    // ---- on view --------------------------------------------------------------------------

    // The horse on view for this caravan, putting it there first if it is not. Null if it
    // could not be placed.
    @Nullable
    public static AbstractHorse show(ServerLevel level, Caravan caravan, double x, double y, double z, float yaw) {
        final Mount mount = caravan.mount().orElse(null);
        if (mount == null) {
            return null;
        }
        final UUID shown = SHOWN.get(caravan.id());
        if (shown != null) {
            final Entity existing = level.getEntity(shown);
            if (existing instanceof AbstractHorse horse && horse.isAlive()) {
                return horse;
            }
            SHOWN.remove(caravan.id());
        }
        final Entity entity = EntityType.loadEntityRecursive(mount.horse().copy(), level, loaded -> {
            loaded.moveTo(x, y, z, yaw, 0.0F);
            return loaded;
        });
        if (!(entity instanceof AbstractHorse horse)) {
            return null;
        }
        if (level.getEntity(horse.getUUID()) != null) {
            return null;
        }
        horse.addTag(TAG);
        horse.setNoAi(true);
        horse.setPersistenceRequired();
        if (!level.addFreshEntity(horse)) {
            return null;
        }
        SHOWN.put(caravan.id(), horse.getUUID());
        return horse;
    }

    // Takes the horse back off view and writes it into the caravan record, so damage it took
    // in front of a player is kept. No-op when it is not on view.
    public static void hide(MinecraftServer server, Caravan caravan) {
        final UUID shown = SHOWN.remove(caravan.id());
        if (shown == null) {
            return;
        }
        final Entity entity = findEntity(server, shown);
        if (!(entity instanceof AbstractHorse horse) || !horse.isAlive()) {
            return;
        }
        horse.ejectPassengers();
        horse.removeTag(TAG);
        horse.setNoAi(false);
        final CompoundTag tag = new CompoundTag();
        if (horse.saveAsPassenger(tag) && caravan.mount().isPresent()) {
            caravan.setMount(Optional.of(caravan.mount().get().withHorse(tag)));
        }
        horse.discard();
        if (icyLoaded()) {
            IcyHorses.discardCart(horse);
        }
    }

    // The caravan was lost on the road with its horse on view. The horse bolts: it stays in the
    // world as an ordinary horse where it stood, rather than vanishing in front of somebody.
    // Off view, a lost caravan's horse is lost with it.
    public static void bolt(MinecraftServer server, UUID caravanId) {
        final UUID shown = SHOWN.remove(caravanId);
        if (shown == null) {
            return;
        }
        final Entity entity = findEntity(server, shown);
        if (entity != null) {
            entity.ejectPassengers();
            free(entity);
        }
    }

    public static boolean isShown(UUID caravanId) {
        return SHOWN.containsKey(caravanId);
    }

    private static void free(Entity entity) {
        entity.removeTag(TAG);
        if (entity instanceof net.minecraft.world.entity.Mob mob) {
            mob.setNoAi(false);
        }
    }

    @Nullable
    private static Entity findEntity(MinecraftServer server, UUID entityId) {
        for (ServerLevel level : server.getAllLevels()) {
            final Entity entity = level.getEntity(entityId);
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }

    @Nullable
    private static UUID caravanShowing(UUID entityId) {
        for (Map.Entry<UUID, UUID> entry : SHOWN.entrySet()) {
            if (entry.getValue().equals(entityId)) {
                return entry.getKey();
            }
        }
        return null;
    }

    // ---- events -----------------------------------------------------------------------------

    public static void register() {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(Mounts::onJoin);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(Mounts::onInteract);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(Mounts::onInteractAt);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(Mounts::onDeath);
    }

    // A tagged horse loading from a chunk while no caravan is showing it is a leftover copy of
    // a horse whose real record is a caravan's (saved with the chunk before a restart, or left
    // when the chunk unloaded under it). The record is the horse, so the copy goes.
    private static void onJoin(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !event.loadedFromDisk()) {
            return;
        }
        final Entity entity = event.getEntity();
        if (entity.getTags().contains(TAG) && caravanShowing(entity.getUUID()) == null) {
            event.setCanceled(true);
        }
    }

    private static void onInteract(net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteract event) {
        if (event.getTarget().getTags().contains(TAG)) {
            event.setCanceled(true);
        }
    }

    private static void onInteractAt(
            net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteractSpecific event) {
        if (event.getTarget().getTags().contains(TAG)) {
            event.setCanceled(true);
        }
    }

    // The horse died in view. It is dead (the user's ruling); the caravan carries on on foot from
    // where it is, at walking pace for what is left of the road.
    private static void onDeath(net.neoforged.neoforge.event.entity.living.LivingDeathEvent event) {
        final Entity entity = event.getEntity();
        if (entity.level().isClientSide() || !entity.getTags().contains(TAG)) {
            return;
        }
        final UUID caravanId = caravanShowing(entity.getUUID());
        if (caravanId == null) {
            return;
        }
        SHOWN.remove(caravanId);
        entity.removeTag(TAG);
        final MinecraftServer server = entity.level().getServer();
        if (server != null) {
            CaravanService.mountDied(server, caravanId);
        }
    }

    // ---- horses waiting to get home ---------------------------------------------------------

    record Waiting(ResourceKey<Level> dimension, Mount mount) {
        static final Codec<Waiting> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Waiting::dimension),
                Mount.CODEC.fieldOf("mount").forGetter(Waiting::mount)
        ).apply(instance, Waiting::new));
    }

    // Horses whose return leg reached a stable nobody had loaded. Saved, so a restart does not
    // lose a horse that has come home but not yet walked in.
    public static final class Returns extends SavedData {
        private static final String ID = "thee_caravan_mount_returns";
        private static final Codec<List<Waiting>> LIST = Waiting.CODEC.listOf();
        final List<Waiting> waiting = new ArrayList<>();

        static Returns get(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(
                    new SavedData.Factory<>(Returns::new, Returns::load, null), ID);
        }

        void add(ResourceKey<Level> dimension, Mount mount) {
            waiting.add(new Waiting(dimension, mount));
            setDirty();
        }

        public int size() {
            return waiting.size();
        }

        private static Returns load(CompoundTag tag, HolderLookup.Provider registries) {
            final Returns returns = new Returns();
            LIST.parse(NbtOps.INSTANCE, tag.get("waiting")).result().ifPresent(returns.waiting::addAll);
            return returns;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            LIST.encodeStart(NbtOps.INSTANCE, waiting).result().ifPresent(encoded -> tag.put("waiting", encoded));
            return tag;
        }
    }

    public static int waitingToReturn(MinecraftServer server) {
        return Returns.get(server).size();
    }
}
