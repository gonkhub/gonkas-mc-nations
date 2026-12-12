package com.thee.the_e.sculk;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.nation.NationService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

// The Sculk: growth, stages, assault and the bounty.
//
// WHY THIS IS THE MOST IMPORTANT UNBUILT THING. `thee 1.24.0` removed every spur faucet in the
// pack on the principle that spurs are an imperial currency — earned by trading between
// colonies and spent on empire-scale operations. That left exactly one faucet in the design,
// and it is this one: **spurs are minted as the reward for beating back the Sculk, paid to the
// empire that ran the campaign.** Until this existed there was no money in the world at all.
//
// EVERYTHING ITERATES NODES, NEVER CHUNKS. SCULK.md's one hard constraint is a 3-4 GB server
// across a world with no border, and the answer it settled on is a region model: coverage is
// derived from a short list of nodes by distance test, so *"a stage-4 node 30k out costs the
// same as a stage-0 one while nobody is there, and is correct the moment somebody arrives."*
// Nothing here loads a chunk, and nothing here is per-block.
public final class SculkService {

    private SculkService() {
    }

    // ---- stages and reach ------------------------------------------------------------

    // The stage a node has reached, 0-4, from its mass crossing configured thresholds.
    //
    // DERIVED, NEVER STORED. SCULK.md lists `stage` as a field but also as *"derived from
    // mass crossing thresholds"* — and derived wins, because a stored stage is a second copy
    // of a fact that can disagree with the first after any config change.
    public static int stage(SculkNode node) {
        return node.dormant() ? 0 : stageOf(node, node.mass());
    }

    // The stage a given amount of mass would put this node at, band ceiling included.
    //
    // Split out so the kill lump can ask about the node's PEAK mass rather than its current
    // mass — see kill(). Ignores dormancy on purpose: a node that has just been killed is
    // dormant by the time its bounty is priced, and the price is about what it was.
    public static int stageOf(SculkNode node, long mass) {
        final MarketConfig.Sculk config = MarketData.config().sculk();
        int reached = 0;
        for (int candidate = 1; candidate <= 4; candidate++) {
            if (mass >= config.massFor(candidate)) {
                reached = candidate;
            }
        }
        return Math.min(reached, ceilingFor(node));
    }

    // How far the field reaches, in chunks.
    public static int radiusChunks(SculkNode node) {
        return MarketData.config().sculk().radiusFor(stage(node));
    }

    // The stage felt at one chunk: the node's own stage inside its radius, nothing outside.
    //
    // UNIFORM RATHER THAN FALLING OFF WITH DISTANCE, deliberately. SCULK.md defines stages as
    // properties of the NODE (*"Stage 2: a visible zone on the map. Land stops being
    // claimable"*), so a gradient would make "is this chunk claimable" depend on where in the
    // zone it sits — a border players could not see and would discover one failed claim at a
    // time. A hard edge is legible: inside the ring or outside it.
    public static int stageAt(SculkNode node, ChunkPos chunk) {
        if (node.dormant()) {
            return 0;
        }
        final int stage = stage(node);
        if (stage <= 0) {
            return 0;
        }
        final int radius = radiusChunks(node);
        final ChunkPos centre = new ChunkPos(node.pos());
        final int dx = Math.abs(chunk.x - centre.x);
        final int dz = Math.abs(chunk.z - centre.z);
        // Chebyshev, so the zone is a square — the same shape as a colony claim, drawn the
        // same way on the map, and compared with one chunk subtraction rather than a sqrt.
        return Math.max(dx, dz) <= radius ? stage : 0;
    }

    // ---- the concentric world --------------------------------------------------------

    // Which band of the world this node sits in: 0 core, 1 middle, 2 frontier.
    //
    // THE SAME MECHANIC THAT MAKES THE FRONTIER LUCRATIVE MAKES IT DANGEROUS, which is
    // SCULK.md's reason for doing this at all: *"Core nodes stay at stage 1-2 and are a
    // starter threat. Far Reaches nodes climb to stage 4 and are why an extraction outpost at
    // 30k needs walls and cannons… with no second system required."*
    //
    // Measured from world origin on the horizontal plane only. Depth is not distance from
    // civilisation — every Ancient City is deep.
    public static int band(SculkNode node) {
        final MarketConfig.Sculk config = MarketData.config().sculk();
        final long x = node.pos().getX();
        final long z = node.pos().getZ();
        final double distance = Math.sqrt((double) (x * x + z * z));
        if (distance <= config.coreRadiusBlocks()) {
            return 0;
        }
        return distance >= config.frontierRadiusBlocks() ? 2 : 1;
    }

    private static String bandName(SculkNode node) {
        return switch (band(node)) {
            case 0 -> "core";
            case 2 -> "frontier";
            default -> "middle";
        };
    }

    public static int ceilingFor(SculkNode node) {
        return MarketData.config().sculk().ceilingFor(bandName(node));
    }

    // ---- growth ----------------------------------------------------------------------

    // Feeds every node on a schedule. O(nodes), touches no chunks.
    public static void tick(MinecraftServer server) {
        final MarketConfig.Sculk config = MarketData.config().sculk();
        final long gameTime = server.overworld().getGameTime();
        if (config.cycleTicks() <= 0 || gameTime % config.cycleTicks() != 0L) {
            return;
        }
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return;
        }
        for (SculkNode node : data.all()) {
            if (node.dormant()) {
                // DEAD, NOT SLEEPING. A node is only ever dormant because somebody
                // destroyed its Heart, and that is permanent: the cluster never
                // spreads, spawns or appears on the map again.
                //
                // This used to call reseed(), which let a stage-4 neighbour retake a
                // dormant node. SCULK.md defended that as "what stops the blight
                // being a checklist" - but it also meant a siege somebody won could
                // be undone by something on the far side of the map, and it made one
                // city's fate depend on another's. Cities are independent now:
                // killing one Heart leaves every other city untouched.
                //
                // The sculk stays a standing threat because the world is infinite
                // and undiscovered cities keep appearing as people explore, not
                // because cleared ground comes back.
                continue;
            }
            final int before = stage(node);
            // INCOME, THEN SPEND. A city no longer grows because time passed; it grows
            // because it could afford to.
            //
            // It used to add mass directly here, at a rate scaled by band and pressure.
            // Same inputs, but routing them through a pool means the thing that makes a
            // city spread is the same thing that lets it send waves - so a hotspot
            // players are pressing gets visibly worse on both fronts at once, instead of
            // spreading and raiding on two unrelated schedules.
            //
            // A forgotten node still creeps, because an ignored node is never safe
            // (SCULK.md) - it just creeps at the speed of almost no income.
            //
            // Asked once per node per cycle, not per tick: this is the coarsest loop in
            // the system and the right place for an O(settlements) question.
            final MarketConfig.SculkStamina purse = MarketData.config().sculkStamina();
            node.addStamina(incomePerCycleFor(server, node), purse.cap());

            final long spend = Math.min(node.stamina(), purse.growthSpendPerCycle());
            if (spend > 0L && node.spend(spend)) {
                node.setMass(node.mass() + spend * purse.massPerPoint());
            }
            node.setGrownTick(gameTime);
            announce(server, node, before);
        }
        data.touch();
    }

    // Mass from a death inside a node's field.
    //
    // THE MAIN CHANNEL, per SCULK.md — *"mob deaths inside its field, which is the main
    // channel; colony citizen deaths, worth much more, so sculk near a nation feeds faster;
    // player deaths, worth the most."* Which means a nation that lets a node sit on its
    // doorstep is actively feeding it, and that fighting in a sculk-held zone is a cost.
    //
    // WHAT THIS CITY EARNS A CYCLE, as one definition.
    //
    // Public because `/sculk pressure` prints it, and that number has to be the one the
    // growth cycle actually uses - a display that recomputes it from the same three inputs
    // is a second definition waiting to drift from the first.
    public static long incomePerCycleFor(MinecraftServer server, SculkNode node) {
        final MarketConfig.SculkStamina purse = MarketData.config().sculkStamina();
        final double pressure = SculkPressure.at(server, node).growthMultiplier();
        return Math.round(purse.incomePerCycle()
                * MarketData.config().sculk().growthFor(bandName(node)) * pressure);
    }

    // ---- being cut back ---------------------------------------------------------------

    // THE BLOCKS THAT COUNT AS THIS CITY'S FLESH.
    //
    // Listed rather than taken from a tag: `BlockTags.SCULK_REPLACEABLE` is what sculk can
    // grow OVER (stone, dirt, deepslate), so a tag check would pay a city for every block
    // mined anywhere inside its reach and turn a quarry into an invasion.
    private static final Set<Block> SCULK_FLESH = Set.of(
            Blocks.SCULK, Blocks.SCULK_VEIN, Blocks.SCULK_CATALYST, Blocks.SCULK_SENSOR,
            Blocks.CALIBRATED_SCULK_SENSOR, Blocks.SCULK_SHRIEKER);

    // Cutting the sculk back MAKES THAT CITY RICHER, not weaker.
    //
    // This is the second pressure source, and the one players control directly. A city next
    // to nobody earns almost nothing and is harmless; start clearing its ground and it can
    // suddenly afford to spread and to send waves. Clearing a hotspot is therefore a
    // commitment - get in, kill the Heart, and it is over permanently - rather than a chore
    // you can poke at for an afternoon and walk away from having only angered it.
    //
    // One block break is one arithmetic lookup against the node list, same shape as onDeath,
    // because people strip-mine.
    public static void onSculkBroken(ServerLevel level, BlockPos pos, BlockState state) {
        if (!SCULK_FLESH.contains(state.getBlock())) {
            return;
        }
        creditDestruction(level.getServer(), level.dimension(), new ChunkPos(pos));
    }

    // The player-free half, so the harness can test this without a FakePlayer the dev
    // server does not have. Returns whether anything was credited.
    public static boolean creditDestruction(MinecraftServer server, ResourceKey<Level> dimension,
            ChunkPos chunk) {
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return false;
        }
        final SculkNode node = data.strongestAt(dimension, chunk);
        if (node == null || node.dormant()) {
            return false;
        }
        final MarketConfig.SculkStamina purse = MarketData.config().sculkStamina();
        if (purse.perBlockDestroyed() <= 0L) {
            return false;
        }
        node.addStamina(purse.perBlockDestroyed(), purse.cap());
        data.touch();
        return true;
    }

    // ONE DISTANCE TEST PER DEATH AGAINST THE NODE LIST. Deaths are not rare, so this is kept
    // to arithmetic: no chunk reads, no pathfinding, no entity scans.
    public static void onDeath(ServerLevel level, LivingEntity dead) {
        final MinecraftServer server = level.getServer();
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return;
        }
        // feedableAt, not strongestAt: a city that has not woken yet holds no territory,
        // and feeding is how it wakes. See SculkData.feedableAt.
        final SculkNode node = data.feedableAt(level.dimension(), dead.chunkPosition());
        if (node == null) {
            return;
        }
        final MarketConfig.Sculk config = MarketData.config().sculk();
        final long gain = massForDeath(dead, config);
        if (gain <= 0L) {
            return;
        }
        final int before = stage(node);
        node.setMass(node.mass() + gain);
        data.touch();
        announce(server, node, before);
    }

    private static long massForDeath(LivingEntity dead, MarketConfig.Sculk config) {
        if (dead instanceof Player) {
            return config.massPerPlayerDeath();
        }
        // A Minecolonies citizen is an ordinary mob to vanilla, so it has to be recognised by
        // type rather than by interface — `thee` does not compile against the entity classes
        // and must not start now. The id is stable across Minecolonies versions.
        final ResourceLocation type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                .getKey(dead.getType());
        if (type != null && "minecolonies".equals(type.getNamespace())
                && type.getPath().contains("citizen")) {
            return config.massPerCitizenDeath();
        }
        return config.massPerMobDeath();
    }

    // ---- assault ---------------------------------------------------------------------

    // A player strikes a Heart. Returns the mass actually removed.
    //
    // MASS, NOT BLOCK HEALTH. Minecraft blocks have no hit points, so *"damaging the Heart
    // removes mass, which shrinks the radius immediately and visibly"* is modelled as: each
    // strike chips a configured amount off the node and the block itself never breaks until
    // the mass is gone. That is also why the Heart is unbreakable by ordinary mining — a
    // pickaxe should not be able to skip the siege.
    //
    // PAID PER STRIKE, SMALL. A raid that fails still earned something, and the shrinking ring
    // on the map is visibly worth money while the fight is still going. The large payment is
    // the lump on the kill, below.
    public static long strike(ServerLevel level, BlockPos pos, ServerPlayer player) {
        final MinecraftServer server = level.getServer();
        final SculkData data = SculkData.get(server);
        final SculkNode node = data.at(level.dimension(), pos);
        if (node == null || node.dormant() || node.mass() <= 0L) {
            return 0L;
        }
        final MarketConfig.Sculk config = MarketData.config().sculk();
        final long removed = Math.min(node.mass(), Math.max(1L, config.massPerStrike()));
        final int before = stage(node);

        node.setMass(node.mass() - removed);
        node.addContribution(player.getUUID(), removed);
        data.touch();

        final long paid = SculkSwitch.bounty() ? Math.round(removed * config.bountyPerMass()) : 0L;
        if (paid > 0L) {
            pay(server, player, paid, "cutting back " + node.describe());
        }

        if (node.mass() <= 0L) {
            kill(server, data, node, player);
        } else {
            announce(server, node, before);
        }
        return removed;
    }

    // The Heart is destroyed: the node goes dormant and the lump is split by contribution.
    //
    // DORMANT, NOT DELETED (SCULK.md). The land becomes claimable and the city is still
    // there — and a stage-4 neighbour can take it back, which is the standing-pressure rule.
    // Deleting the node would also lose the one fact that makes re-seeding possible.
    // Destroys a node's Heart, for the test harness.
    //
    // `strike` is the real path and needs a ServerPlayer, which a dedicated-server console
    // does not have - so the one promise this system makes to players, that a destroyed
    // Heart is permanent, would otherwise be untestable headless. Named so nobody mistakes
    // it for a gameplay path: it pays no bounty and records no contribution.
    // Credits and debits a city's purse, for the test harness.
    //
    // `addStamina` and `spend` stay package-private so nothing outside the sculk system
    // can mint points - the whole balance rests on income being earned. These are the
    // narrow way through, named so nobody mistakes either for a gameplay path.
    public static void harnessEarn(SculkNode node, long amount) {
        node.addStamina(amount, MarketData.config().sculkStamina().cap());
    }

    public static boolean harnessSpend(SculkNode node, long amount) {
        return node.spend(amount);
    }

    public static void harnessKill(SculkNode node) {
        node.setMass(0L);
        node.setDormant(true);
    }

    private static void kill(MinecraftServer server, SculkData data, SculkNode node,
            ServerPlayer finisher) {
        final MarketConfig.Sculk config = MarketData.config().sculk();
        // PRICED ON THE HIGHEST STAGE THE NODE EVER REACHED.
        //
        // This took two goes to get right, and the test harness found both. It originally read
        // `stage(node)` — but `strike` subtracts the killing blow's mass BEFORE calling here,
        // so the node read as 0 and every kill paid the stage-1 lump. The obvious fix, passing
        // the stage as of the final strike, was ALSO wrong and the harness proved it: grinding
        // a stage-4 node down means the last strike lands when it is already below the stage-1
        // threshold, so a 30,000-mass node still paid 20,000 instead of 900,000.
        //
        // *"Priced on the stage the node HAD"* has to mean the highest stage it ever reached,
        // or a siege is punished for succeeding — the harder the fight, the lower the stage by
        // the time it ends. `peakMass` is that history, tracked in `SculkNode.setMass` so no
        // feeding path can forget to update it.
        //
        // The clamp to 1 is kept for a node killed from nothing — `/sculk feed` to zero, or a
        // node forced to 0 mass — which never had a stage at all.
        final int stage = Math.max(1, stageOf(node, node.peakMass()));
        final long lump = SculkSwitch.bounty() ? config.killBountyFor(stage) : 0L;

        node.setDormant(true);
        node.setMass(0L);

        final Map<UUID, Long> shares = node.mutableContributions();
        final long total = node.contributedTotal();
        if (lump > 0L && total > 0L) {
            for (Map.Entry<UUID, Long> entry : shares.entrySet()) {
                final long share = Math.round((double) lump * entry.getValue() / (double) total);
                if (share <= 0L) {
                    continue;
                }
                final ServerPlayer online = server.getPlayerList().getPlayer(entry.getKey());
                if (online != null) {
                    pay(server, online, share, "the fall of " + node.describe());
                } else {
                    // OFFLINE CONTRIBUTORS ARE STILL PAID, through their nation. A siege runs
                    // over sessions by design, so "you had to be there at the end" would make
                    // the first three nights' work worthless and the last strike everything.
                    payNation(server, entry.getKey(), share, "the fall of " + node.describe());
                }
            }
        } else if (lump > 0L) {
            // No recorded contributions at all — a node killed by `/sculk damage`, or one
            // whose contributions were cleared by a re-seed. The finisher takes it.
            pay(server, finisher, lump, "the fall of " + node.describe());
        }
        node.clearContributions();
        data.touch();

        theE.LOGGER.info("[{}] sculk: {} DESTROYED at stage {} - {} spurs paid out",
                theE.MODID, node.describe(), stage, lump);
        announceToAll(server, "The Sculk has been driven out of " + node.describe()
                + " (stage " + stage + ")");
    }

    // ---- the bounty ------------------------------------------------------------------

    // Pays a contributor. THE ONE FAUCET IN THE PACK.
    //
    // PAID TO THE EMPIRE SEAT ABOVE THE PLAYER'S NATION, which is the user's decision and the
    // reason the empire layer has an income at all: *"an empire is the source of spurs by being
    // the entity that's getting paid for defeating sculk."* A vassal's war effort feeds its
    // overlord's war chest, and the seat is the one expected to spend it — buying up resources
    // from its members, which is what gives those members something to sell.
    //
    // A PLAYER WITH NO NATION IS PAID IN COINS instead. A solo player is not locked out of the
    // only faucet in the world, but a nation earns more from the same fight, because spurs in a
    // treasury can buy services and spurs in a pocket cannot. That asymmetry is the recruiting
    // pitch for the whole politics layer.
    private static void pay(MinecraftServer server, ServerPlayer player, long spurs, String why) {
        if (payNation(server, player.getUUID(), spurs, why)) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "[" + theE.MODID + "] " + com.thee.the_e.debug.DebugLog.spurs(spurs)
                            + " spurs paid to your nation for " + why));
            return;
        }
        // No nation: physical coins, which also needs Numismatics to exist.
        if (!com.thee.the_e.market.NumismaticsIntegration.isAvailable()) {
            return;
        }
        final long unplaced = com.thee.the_e.market.CoinPurse.depositConsolidated(
                player.getInventory(), spurs);
        if (unplaced > 0L) {
            theE.LOGGER.warn("[{}] sculk bounty: {} of {} spurs would not fit in {}'s inventory",
                    theE.MODID, unplaced, spurs, player.getName().getString());
        }
        player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "[" + theE.MODID + "] " + com.thee.the_e.debug.DebugLog.spurs(spurs - unplaced)
                        + " spurs in coin for " + why
                        + " - a nation would have banked it instead"));
    }

    // Credits the nation that holds a colony this player owns.
    // False when the player has no nation, so the caller can fall back to coins.
    //
    // THE CHAIN: player -> colony they own -> nation holding it. (There was a fourth hop up the
    // vassal chain to an empire seat; the 2026-11-22 membership rework removed it, so a member
    // colony's bounty goes to the nation it joined.) The first colony found is used; a player
    // owning colonies in two nations is a case this deliberately does not try to be clever about.
    private static boolean payNation(MinecraftServer server, UUID player, long spurs, String why) {
        if (spurs <= 0L) {
            return false;
        }
        final SettlementData data = SettlementData.get(server);
        for (Settlement settlement : data.all()) {
            if (settlement.owner().isEmpty() || !settlement.owner().get().equals(player)) {
                continue;
            }
            final Nation holder = NationService.holding(data.nations(), settlement.id());
            if (holder == null) {
                continue;
            }
            final Nation paid = holder;
            paid.deposit(spurs);
            data.setDirty();
            theE.LOGGER.info("[{}] sculk bounty: {} spurs to \"{}\" for {}",
                    theE.MODID, spurs, paid.name(), why);
            return true;
        }
        return false;
    }

    // ---- discovery -------------------------------------------------------------------

    // Records any Ancient City in a chunk as it loads.
    //
    // LAZY, AND IT HAS TO BE. There is no way to enumerate every Ancient City in an infinite
    // world without generating it, so nodes appear as the world is explored. A node starts at
    // zero mass and is therefore stage 0 — *"Ancient City as vanilla"* — so discovery is
    // invisible and nothing is lost by it happening late. `sparsestructures` already controls
    // how many exist.
    //
    // Reads the chunk's own structure starts, which are already in memory because the chunk
    // just loaded. No structure lookup, no search, no generation.
    public static void onChunkLoad(ServerLevel level, ChunkAccess chunk) {
        final Map<Structure, StructureStart> starts = chunk.getAllStarts();
        if (starts.isEmpty()) {
            return;
        }
        final var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        for (Map.Entry<Structure, StructureStart> entry : starts.entrySet()) {
            final ResourceLocation id = registry.getKey(entry.getKey());
            if (id == null || !ANCIENT_CITY.equals(id)) {
                continue;
            }
            final BlockPos centre = entry.getValue().getBoundingBox().getCenter();
            final SculkData data = SculkData.get(level.getServer());
            if (!data.has(level.dimension(), centre)) {
                data.discover(level.dimension(), centre, level.getGameTime());
            } else {
                // Known already, but possibly from before cities started at stage 2.
                // Costs one map lookup on the rare chunk that holds a city start.
                data.raiseToStartingStage(level.dimension(), centre,
                        MarketData.config().sculk().massFor(
                                MarketData.config().sculkTerrain().startingStage()));
            }
        }
    }

    private static final ResourceLocation ANCIENT_CITY =
            ResourceLocation.withDefaultNamespace("ancient_city");

    // ---- claims ----------------------------------------------------------------------

    // Can a colony hold this chunk?
    //
    // SCULK.md: *"A chunk at stage >= 2 cannot be claimed."* Read by ClaimService, which is
    // the only thing in `thee` that writes a claim. It does NOT un-claim ground the sculk
    // reaches — *"that would punish absence, which the pack refuses to do."*
    public static boolean claimable(MinecraftServer server, ResourceKey<Level> dimension,
            ChunkPos chunk) {
        if (!SculkSwitch.enabled()) {
            return true;
        }
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return true;
        }
        final SculkNode node = data.strongestAt(dimension, chunk);
        return node == null || stageAt(node, chunk) < 2;
    }

    // ---- telling people --------------------------------------------------------------

    // Announced only when a node CHANGES STAGE, never per growth cycle. A node gains mass every
    // few minutes forever; saying so would be noise, and the stage is the only thing that
    // changes what the sculk does.
    private static void announce(MinecraftServer server, SculkNode node, int before) {
        final int now = stage(node);
        if (now == before) {
            return;
        }
        theE.LOGGER.info("[{}] sculk: {} stage {} -> {} (mass {}, band {})", theE.MODID,
                node.describe(), before, now, node.mass(), bandName(node));
        if (now > before && now >= 2) {
            announceToAll(server, "The Sculk at " + node.describe()
                    + " has grown to stage " + now);
        }
    }

    // SERVER-WIDE, because the Sculk is the pack's antagonist and a growing node is news for
    // everybody, not only whoever happens to be nearby. Seven intermittent players cannot
    // discover a stage-4 node by walking into it.
    private static void announceToAll(MinecraftServer server, String message) {
        server.getPlayerList().broadcastSystemMessage(
                net.minecraft.network.chat.Component.literal("[" + theE.MODID + "] " + message),
                false);
    }

    // Adds mass by hand, for `/sculk feed`. Goes through the same stage announcement as
    // growth does, so a node crossing a threshold under a test reads exactly as it would in
    // play rather than silently.
    public static void feed(MinecraftServer server, SculkNode node, long mass) {
        final int before = stage(node);
        node.setMass(node.mass() + Math.max(0L, mass));
        SculkData.get(server).touch();
        announce(server, node, before);
    }
}
