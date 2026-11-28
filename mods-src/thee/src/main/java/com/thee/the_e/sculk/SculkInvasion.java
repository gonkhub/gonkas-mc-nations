package com.thee.the_e.sculk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.colony.ColonyLevel;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.nation.NationService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

// Sculk invasions: what an EMPIRE's border gets instead of an ordinary raid.
//
// THE DISTINCTION, in the user's words: *"Minecolonies default raids are perfect for an
// individual colony, but if an empire's border is up against sculk, then that border becomes
// subject to a sculk invasion which can be much harder than Minecolonies raids since it's our
// big bad global front PvE enemy."*
//
// So the two systems are left to do different jobs, and neither is replaced:
//
//   Minecolonies raid     any colony, any time, its own schedule and difficulty  (untouched)
//   Sculk invasion        any colony whose border touches a live node            (this file)
//
// Until 1.41.0 only colonies in a nation of two or more were invaded, as "the cost of
// empire". That made staying alone a safety strategy, and it was dropped on 2026-11-22:
// the Sculk threatens whoever lives next to it.
//
// NOTHING HERE TICKS PER CHUNK OR PER MOB. One pass per in-game day over nodes x settlements,
// both of which are short lists, and a single burst of spawns when an invasion actually fires.
// BLIGHT.md's rule was *"no custom ticking spawner"*; a one-shot burst at an event is not one.
public final class SculkInvasion {

    private SculkInvasion() {
    }

    // Per-colony cooldowns, by colony id. In memory only, deliberately.
    //
    // A COOLDOWN THAT RESETS ON RESTART IS THE RIGHT TRADE HERE. Persisting it would mean
    // another SavedData, or another field on a node that has nothing to do with nodes, to
    // prevent at worst one extra invasion after a restart — and a server that restarts often
    // enough for that to matter has a bigger problem. The cycle itself is once per in-game day,
    // so even a fresh map cannot produce a flood.
    private static final Map<Integer, Long> lastInvaded = new HashMap<>();

    public static void clear() {
        lastInvaded.clear();
    }

    // ---- the pass --------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        final MarketConfig.Invasions config = MarketData.config().invasions();
        if (config.cycleTicks() <= 0) {
            return;
        }
        final long gameTime = server.overworld().getGameTime();
        if (gameTime % config.cycleTicks() != 0L) {
            return;
        }
        // One implementation of the sweep, shared with the harness, so the cooldown the
        // scheduled pass relies on is the same code a test can exercise. It repeats the
        // "is there anything to do" guards rather than this method duplicating them: no
        // Minecolonies, no nodes or no nations each mean nothing to invade, and independent
        // colonies are Minecolonies' business.
        sweepRespectingCooldown(server);
    }

    // Fires every eligible invasion right now, ignoring the cycle and the cooldowns.
    //
    // For `/sculk invade`, and it exists because the alternative is untestable: an invasion
    // needs an empire, a bordering stage-2 node and an in-game day of waiting before anybody
    // can find out whether the spawn code works. Returns how many were sent.
    //
    // The COOLDOWN IS STILL RECORDED, so forcing one does not then let the scheduled pass fire
    // a second wave at the same colony a minute later.
    public static int forceNow(MinecraftServer server) {
        return sweep(server, false);
    }

    // The same sweep, but honouring the per-colony cooldown.
    //
    // THIS EXISTS BECAUSE THE COOLDOWN WAS OTHERWISE UNTESTABLE, which the test harness found.
    // `forceNow` deliberately ignores it, and the scheduled pass is the only other caller - and
    // that one only runs on a cycle boundary, so nothing could demonstrate that a colony under
    // pressure is actually spared a second wave. Now `/theetest invasion` can.
    public static int sweepRespectingCooldown(MinecraftServer server) {
        return sweep(server, true);
    }

    private static int sweep(MinecraftServer server, boolean respectCooldown) {
        if (!ColonyIntegration.isAvailable()) {
            return 0;
        }
        final SculkData sculk = SculkData.get(server);
        final SettlementData data = SettlementData.get(server);
        if (sculk.all().isEmpty() || data.nations().isEmpty()) {
            return 0;
        }
        final MarketConfig.Invasions config = MarketData.config().invasions();
        final MarketConfig.SculkStamina purse = MarketData.config().sculkStamina();
        final long gameTime = server.overworld().getGameTime();
        int sent = 0;
        for (Exposure exposure : exposures(server, data, sculk, config)) {
            if (respectCooldown) {
                final Long last = lastInvaded.get(exposure.colony().id());
                if (last != null && gameTime - last < config.cooldownTicks()) {
                    continue;
                }
            }
            // AN INVASION HAS TO BE PAID FOR, and it is the most expensive thing a city
            // can do. A quiet city never earns enough, which is the whole point: a wave
            // only arrives where players have been crowding or cutting at a hotspot long
            // enough to make it rich. Bordering an empire is no longer sufficient on its
            // own - it just means the bill can be run up.
            //
            // Priced off the same flag as the cooldown, so `/sculk invade` skips it.
            // That command is the operator override and already ignores the cooldown;
            // making it obey the purse would mean it silently does nothing on a fresh
            // world where no city has saved anything yet, which is exactly when somebody
            // reaches for it.
            final long cost = respectCooldown ? purse.invasionCost() : 0L;
            if (exposure.node().stamina() < cost) {
                continue;
            }
            if (invade(server, data, exposure, config, gameTime)) {
                exposure.node().spend(cost);
                lastInvaded.put(exposure.colony().id(), gameTime);
                sent++;
                // The raid TAKES GROUND, not just lives. Scaled by pressure, so a
                // node pressed against a large empire grows hardest - which is the
                // same curve the passive growth uses, for the same reason.
                final long burst = Math.round(config.massBurst()
                        * SculkPressure.at(server, exposure.node()).growthMultiplier());
                if (burst > 0L) {
                    exposure.node().setMass(exposure.node().mass() + burst);
                    sculk.touch();
                    theE.LOGGER.info("[{}] sculk: invasion of {} pushed {} out by {} mass",
                            theE.MODID, exposure.settlement().name(),
                            exposure.node().describe(), burst);
                }
            }
        }
        return sent;
    }

    // One empire holding whose border touches a node's field.
    private record Exposure(Settlement settlement, ColonyIntegration.ColonyRef colony,
            SculkNode node, int stage) {
    }

    // Which empire holdings are exposed, and to what.
    //
    // "BORDERED UP AGAINST IT" IS MEASURED AS TOUCHING RINGS: the distance between the node's
    // centre chunk and the colony's centre chunk, against the node's reach plus the colony's
    // own claim radius. Both numbers already exist — `SculkService.radiusChunks` and the town
    // hall's claim radius from `tiers.claim_radius` — so this is arithmetic over nodes x
    // settlements and needs no claim map, no chunk reads and nothing loaded.
    //
    // The alternative was to walk the dimension's whole claim map looking for a claimed chunk
    // inside a field. That is thousands of entries for an answer two subtractions give, and it
    // would make the cost of this pass scale with how much territory the server has claimed.
    private static List<Exposure> exposures(MinecraftServer server, SettlementData data,
            SculkData sculk, MarketConfig.Invasions config) {
        final List<Exposure> out = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            // ANY COLONY, since 1.41.0. Invasions used to reach only colonies in a nation of two
            // or more, which made staying small a way to be immune. Decided 2026-11-22: lone
            // colonies can be invaded too. Exposure is still the border touching a live node.
            final StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null) {
                continue;
            }
            final ColonyIntegration.ColonyRef colony =
                    new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension());
            final BlockPos centre = ColonyIntegration.center(colony);
            if (centre == null) {
                continue;
            }
            final int claimRadius = Math.max(0, MarketData.config().tiers()
                    .radiusFor(ColonyLevel.of(server, settlement)));
            final ChunkPos colonyChunk = new ChunkPos(centre);

            SculkNode worst = null;
            int worstStage = 0;
            for (SculkNode node : sculk.in(settlement.dimension())) {
                if (node.dormant()) {
                    continue;
                }
                final int stage = SculkService.stage(node);
                if (stage < config.minStage() || stage <= worstStage) {
                    continue;
                }
                final ChunkPos nodeChunk = new ChunkPos(node.pos());
                final int distance = Math.max(Math.abs(nodeChunk.x - colonyChunk.x),
                        Math.abs(nodeChunk.z - colonyChunk.z));
                if (distance > SculkService.radiusChunks(node) + claimRadius) {
                    continue;
                }
                worst = node;
                worstStage = stage;
            }
            if (worst != null) {
                out.add(new Exposure(settlement, colony, worst, worstStage));
            }
        }
        return out;
    }

    // ---- the invasion ----------------------------------------------------------------

    // Sends one wave at a colony. False when nothing was sent, so the cooldown is not consumed.
    private static boolean invade(MinecraftServer server, SettlementData data, Exposure exposure,
            MarketConfig.Invasions config, long gameTime) {
        final ServerLevel level = server.getLevel(exposure.settlement().dimension());
        if (level == null) {
            return false;
        }
        final BlockPos centre = ColonyIntegration.center(exposure.colony());
        if (centre == null) {
            return false;
        }

        // SOMEBODY HAS TO BE THERE. An invasion into an empty, unloaded colony would spawn
        // mobs nobody can fight, which then kill citizens, which then FEED the node that sent
        // them — a death spiral that runs entirely while the owner is offline. This pack
        // refuses to punish absence, and `SculkService.onDeath` makes that refusal load-bearing
        // rather than merely polite.
        if (config.requirePlayerNearby() && nearestPlayer(level, centre, config) == null) {
            return false;
        }

        final List<EntityType<?>> roster = roster(config, exposure.stage());
        if (roster.isEmpty()) {
            theE.LOGGER.warn("[{}] sculk invasion: no spawnable mobs configured for stage {}",
                    theE.MODID, exposure.stage());
            return false;
        }
        final int count = config.packFor(exposure.stage());
        if (count <= 0) {
            return false;
        }

        // SPAWNED ON THE BORDER FACING THE NODE, not scattered around the colony or dropped in
        // its middle. An invasion should arrive FROM somewhere — a player who looks up and sees
        // which way they came knows which node to go and put down, which is the whole feedback
        // loop this mechanic exists to create.
        final BlockPos from = borderToward(level, centre, exposure.node(), config);
        int spawned = 0;
        for (int i = 0; i < count; i++) {
            final EntityType<?> type = roster.get(level.getRandom().nextInt(roster.size()));
            if (spawnNear(level, from, type, config)) {
                spawned++;
            }
        }
        // A WARDEN AT THE TOP STAGE, one, as the statement rather than the bulk of the fight.
        if (exposure.stage() >= config.wardenFromStage()) {
            if (spawnNear(level, from, EntityType.WARDEN, config)) {
                spawned++;
            }
        }
        if (spawned == 0) {
            return false;
        }

        theE.LOGGER.info("[{}] sculk invasion: {} mob(s) at \"{}\" from {} (stage {})",
                theE.MODID, spawned, exposure.settlement().name(),
                exposure.node().describe(), exposure.stage());
        announce(server, exposure, spawned);
        return true;
    }

    // The roster for a stage, resolved from entity ids in config.
    //
    // CONFIGURED BY ID, NOT HARD-CODED, because the mob set is one of SCULK.md's open questions
    // (*"whether `deeperdarker`, already in the pack, should supply the sculk-held mob set"*).
    // The defaults say yes — it ships `sculk_leech`, `sculk_centipede`, `sculk_snapper`,
    // `stalker` and `shattered`, which is a full escalation ladder with models and sounds
    // already made — but an id that does not resolve is skipped rather than fatal, so removing
    // that mod degrades the invasion instead of breaking the server.
    private static List<EntityType<?>> roster(MarketConfig.Invasions config, int stage) {
        final List<EntityType<?>> types = new ArrayList<>();
        for (String id : config.rosterFor(stage)) {
            final ResourceLocation key = ResourceLocation.tryParse(id);
            if (key == null) {
                continue;
            }
            final Optional<EntityType<?>> type = BuiltInRegistries.ENTITY_TYPE.getOptional(key);
            type.ifPresent(types::add);
        }
        return types;
    }

    // A point on the colony's edge, on the side the node is on.
    private static BlockPos borderToward(ServerLevel level, BlockPos centre, SculkNode node,
            MarketConfig.Invasions config) {
        final int dx = node.pos().getX() - centre.getX();
        final int dz = node.pos().getZ() - centre.getZ();
        final double length = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (length < 1.0D) {
            return centre;
        }
        final int reach = Math.max(16, config.spawnRadiusBlocks());
        final int x = centre.getX() + (int) Math.round(dx / length * reach);
        final int z = centre.getZ() + (int) Math.round(dz / length * reach);
        return new BlockPos(x, centre.getY(), z);
    }

    // Makes a sculk-spawned mob hostile to ANIMALS as well as to people.
    //
    // SCULK.md wants a faction that attacks everything, including passive mobs, so that
    // its kills feed the node and it grows by being in a living place. Vanilla hostiles
    // do not touch animals, so without this the sculk only ever grows from fighting
    // players and colonists - the opposite of "it spreads on its own, slowly".
    //
    // A GOAL ON THE SPAWNED MOB, NOT A MIXIN. The roster is third-party (deeperdarker
    // and friends), and a mixin into their targeting would change every one of those mobs
    // everywhere in the world, including the ones that have nothing to do with the sculk.
    // Adding a goal touches only the individuals the sculk itself summoned, needs no
    // coupling to those mods, and disappears with them.
    //
    // Deliberately NOT persisted: an invader that survives a restart loses the goal and
    // reverts to ordinary behaviour. That is the right failure - the alternative is
    // bookkeeping on every mob the sculk ever made, forever, for a cosmetic difference.
    private static void makeSculkHostile(Entity spawned) {
        if (!(spawned instanceof net.minecraft.world.entity.Mob mob)) {
            return;
        }
        mob.targetSelector.addGoal(3,
                new net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal<>(
                        mob, net.minecraft.world.entity.animal.Animal.class, true));
    }

    // Puts one mob somewhere near a point, on the surface.
    //
    // LOADED CHUNKS ONLY, checked rather than assumed: a spawn into an unloaded chunk would
    // force it to generate, which is exactly the cost BLIGHT.md's whole design exists to avoid.
    // `getHeightmapPos` needs the chunk anyway, so the check is not an extra read.
    private static boolean spawnNear(ServerLevel level, BlockPos around, EntityType<?> type,
            MarketConfig.Invasions config) {
        final int spread = Math.max(4, config.spawnRadiusBlocks() / 3);
        for (int attempt = 0; attempt < 8; attempt++) {
            final int x = around.getX() + level.getRandom().nextInt(spread * 2 + 1) - spread;
            final int z = around.getZ() + level.getRandom().nextInt(spread * 2 + 1) - spread;
            if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
                continue;
            }
            final BlockPos at = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z));
            final Entity spawned = type.spawn(level, at, MobSpawnType.EVENT);
            if (spawned != null) {
                makeSculkHostile(spawned);
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static ServerPlayer nearestPlayer(ServerLevel level, BlockPos centre,
            MarketConfig.Invasions config) {
        final double reach = Math.max(64, config.spawnRadiusBlocks() * 4);
        return level.getNearestPlayer(centre.getX(), centre.getY(), centre.getZ(), reach, false)
                instanceof ServerPlayer player ? player : null;
    }

    // ---- telling people --------------------------------------------------------------

    // SERVER-WIDE, because this is the global front. The user's framing is that the Sculk is
    // *"our big bad global front PvE enemy"*, and an invasion nobody else hears about is a
    // private raid. It also names the node, which is the actionable part: the invasion stops
    // when somebody goes and kills that Heart.
    private static void announce(MinecraftServer server, Exposure exposure, int spawned) {
        final String message = "SCULK INVASION at " + exposure.settlement().name()
                + " - stage " + exposure.stage() + ", " + spawned + " attackers, out of "
                + exposure.node().describe()
                + ". It will keep coming until that heart is destroyed.";
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("[" + theE.MODID + "] " + message), false);
        // The counter, said out loud to whoever can actually buy it. A vassal that has money
        // and does not know this command exists is the commonest way this mechanic would read
        // as unfair rather than hard.
        final SettlementData data = SettlementData.get(server);
        final Optional<UUID> owner = exposure.settlement().owner();
        if (owner.isEmpty()) {
            return;
        }
        final ServerPlayer player = server.getPlayerList().getPlayer(owner.get());
        final Nation holder = NationService.holding(data.nations(), exposure.settlement().id());
        if (player != null && holder != null) {
            player.sendSystemMessage(Component.literal("[" + theE.MODID
                    + "] /nation lease defence \"" + exposure.settlement().name()
                    + "\" buys a mercenary squad from your nation"));
        }
    }
}
