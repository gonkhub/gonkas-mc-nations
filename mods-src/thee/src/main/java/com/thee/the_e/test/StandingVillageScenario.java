package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.settlement.StandingColonies;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

// STANDING COLONIES, WAKING (thee 1.72.0, gonkhub/gonkas-mc-nations#121): a village Minecolonies
// generated asleep becomes a colony with no mayor. Needs real Minecolonies (the rig's
// -Pcolonies); skips without it.
//
// A REAL VILLAGE, NOT A STAND-IN. The vanilla `/place structure minecolonies:medieval_oak_colony`
// (its own code, PlaceCommand.placeStructure) puts down what worldgen would: the same jigsaw
// pieces, the same huts with the same data. Then:
//   - it is huts and no colony, until it is woken
//   - nothing wakes while nobody is near
//   - nor inside the spacing of an outpost, which a colony must keep (#116)
//   - with somebody near, the town hall is a colony with no mayor, and has a name
//   - every hut in the village is a building of it, at the level it was generated at
//   - it is not woken twice
//   - it is on our books as a settlement nobody owns
//   - and a player may then volunteer as its mayor
//
// DEVELOPMENT RUNS ONLY. Every other scenario puts the ground back; a village is two hundred
// blocks of houses and roads and cannot be. So this one refuses to run on a real server.
//
// NOT COVERED: the chunk-load event that calls StandingColonies.notice in play (the rig calls it
// by hand, the village having been placed into chunks already loaded), and the test for a real
// player being near (the rig has no players; the pass is handed a stand-in for it).
final class StandingVillageScenario {

    private static final String STRUCTURE = "minecolonies:medieval_oak_colony";
    // Chunks either side of the middle to load and search. The village is built inside 80 blocks
    // of its middle, which is five chunks; one more for luck.
    private static final int SPAN = 6;
    // Where to try, in blocks from world spawn: well clear of the other scenarios' fixtures.
    private static final int[][] SITES = {{960, 960}, {-960, 960}, {960, -960}, {-960, -960}, {1600, 0}, {0, 1600}};
    private static final int MAX_TRIES = 3;

    private StandingVillageScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded (run the rig with -Pcolonies)");
            return;
        }
        if (net.neoforged.fml.loading.FMLEnvironment.production) {
            report.skip("places a whole village, which cannot be put back; development runs only");
            return;
        }
        final ServerLevel level = server.overworld();
        final Map<BlockPos, ColonyIntegration.Dormant> village = place(source, level);
        if (village == null) {
            report.skip("/place structure " + STRUCTURE + " put down no village with a town hall, at any site tried");
            return;
        }

        BlockPos townHall = null;
        final List<BlockPos> huts = new ArrayList<>();
        for (var entry : village.entrySet()) {
            if (entry.getValue() == ColonyIntegration.Dormant.TOWN_HALL) {
                townHall = entry.getKey();
            } else {
                huts.add(entry.getKey());
            }
        }
        final Map<BlockPos, Integer> levels = new LinkedHashMap<>();
        for (BlockPos pos : village.keySet()) {
            levels.put(pos, ColonyIntegration.hutSchematicLevel(level, pos));
        }
        final SettlementData data = SettlementData.get(server);
        ColonyIntegration.ColonyRef ref = null;
        try {
            report.check("the village has other huts beside its town hall", !huts.isEmpty(), "huts=" + huts.size());
            report.check("it is huts and no colony", ColonyIntegration.colonyAt(server, level.dimension(), townHall) == null,
                    "colony=" + ColonyIntegration.colonyAt(server, level.dimension(), townHall));
            report.check("every hut was generated at a level", levels.values().stream().allMatch(l -> l >= 1),
                    "levels=" + levels.values());

            report.equal("nothing wakes while nobody is near", 0, StandingColonies.pass(server, (l, p) -> false));
            report.check("and the town hall is still asleep",
                    ColonyIntegration.dormant(level, townHall) == ColonyIntegration.Dormant.TOWN_HALL, "");

            // The spacing rule a player's colony is held to (#116) holds for a village as well.
            final BlockPos post = townHall.offset(160, 0, 0);
            com.thee.the_e.outpost.Outposts.found(server, UUID.randomUUID(), TestFixtures.TAG + "outpost",
                    level.dimension(), post);
            try {
                report.equal("a village too near an outpost stays asleep", 0,
                        StandingColonies.pass(server, (l, p) -> true));
            } finally {
                com.thee.the_e.outpost.Outposts.lost(server, level.dimension(), post);
            }

            final int woken = StandingColonies.pass(server, (l, p) -> true);
            ref = ColonyIntegration.colonyAt(server, level.dimension(), townHall);
            if (!report.check("with somebody near, the town hall is a colony", ref != null, "woken=" + woken)) {
                return;
            }
            TestFixtures.rememberColony(level, ref.id());
            report.equal("every hut in the village woke with it", village.size(), woken);
            report.check("it has no mayor", ColonyIntegration.isUnowned(ref) && ColonyIntegration.ownerOf(ref) == null,
                    "owner=" + ColonyIntegration.ownerOf(ref));
            final String name = ColonyIntegration.nameOf(server, ref);
            report.check("and it has a name", name != null && !name.isBlank(), "name=" + name);

            final ColonyIntegration.ColonyStanding standing = ColonyIntegration.standing(ref);
            report.check("its town hall is registered, at level 1 or more", standing.townHallLevel() >= 1,
                    "level=" + standing.townHallLevel());
            report.equal("the town hall at the level it was generated at", levels.get(townHall),
                    ColonyIntegration.buildingLevelAt(ref, townHall));
            report.equal("it has a building for every hut", village.size(), standing.buildings());
            final List<String> wrong = new ArrayList<>();
            for (BlockPos pos : huts) {
                final int built = ColonyIntegration.buildingLevelAt(ref, pos);
                if (built != levels.get(pos)) {
                    wrong.add(pos.toShortString() + " generated " + levels.get(pos) + " built " + built);
                }
            }
            report.check("each hut a building of it, at the level it was generated at", wrong.isEmpty(),
                    String.join("; ", wrong));

            report.equal("it is not woken twice", 0, StandingColonies.pass(server, (l, p) -> true));
            report.check("nor does its town hall read as asleep",
                    ColonyIntegration.dormant(level, townHall) == ColonyIntegration.Dormant.NO, "");

            final Settlement record = data.byId(SettlementData.idForColony(ref));
            report.check("it is on our books as a settlement", record != null, "");
            report.check("that nobody owns", record != null && record.owner().isEmpty(),
                    "owner=" + (record == null ? null : record.owner()));

            final ServerPlayer mayor = net.neoforged.neoforge.common.util.FakePlayerFactory.get(level,
                    new GameProfile(UUID.randomUUID(), "theetest_mayor"));
            report.equal("a player may volunteer as its mayor", StandingColonies.Result.OK,
                    StandingColonies.volunteer(server, mayor, ref));
            report.check("and is then its owner", mayor.getUUID().equals(ColonyIntegration.ownerOf(ref)),
                    "owner=" + ColonyIntegration.ownerOf(ref));
        } finally {
            // The colony goes with the fixtures (TheeTest's teardown). Its record would not: it
            // is retired only on a pass that finds some other colony still standing.
            if (ref != null) {
                data.remove(SettlementData.idForColony(ref));
            }
            StandingColonies.clear();
        }
    }

    // Puts a village down with the vanilla command and returns its sleeping huts, or null when
    // none of the sites tried gave one with a town hall.
    static Map<BlockPos, ColonyIntegration.Dormant> place(CommandSourceStack source, ServerLevel level) {
        return place(source, level, SITES);
    }

    // The same, trying `sites` (block offsets from spawn), so two scenarios do not build on one spot.
    static Map<BlockPos, ColonyIntegration.Dormant> place(CommandSourceStack source, ServerLevel level, int[][] sites) {
        final var structure = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
                .getHolder(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.STRUCTURE,
                        net.minecraft.resources.ResourceLocation.parse(STRUCTURE))).orElse(null);
        if (structure == null) {
            return null;
        }
        final BlockPos spawn = level.getSharedSpawnPos();
        int tries = 0;
        for (int[] site : sites) {
            final ChunkPos middle = new ChunkPos(new BlockPos(spawn.getX() + site[0], 0, spawn.getZ() + site[1]));
            if (!land(level, middle)) {
                continue;
            }
            if (tries++ >= MAX_TRIES) {
                break;
            }
            // /place refuses ground that is not loaded; this is the rig's stand-in for a player
            // having walked up.
            for (int x = middle.x - SPAN; x <= middle.x + SPAN; x++) {
                for (int z = middle.z - SPAN; z <= middle.z + SPAN; z++) {
                    level.getChunk(x, z);
                }
            }
            // `/place structure`, called and not typed: a command run from inside a command is
            // put off until the outer one ends, which is after this scenario has looked. The
            // server's own source, because the console's has no level on a dedicated server.
            try {
                net.minecraft.server.commands.PlaceCommand.placeStructure(
                        source.getServer().createCommandSourceStack().withSuppressedOutput(), structure,
                        new BlockPos(middle.getMiddleBlockX(), 64, middle.getMiddleBlockZ()));
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException refused) {
                // No village would generate here (one start in twenty-one is empty by design).
                continue;
            }

            final Map<BlockPos, ColonyIntegration.Dormant> found = new LinkedHashMap<>();
            boolean townHall = false;
            for (int x = middle.x - SPAN; x <= middle.x + SPAN; x++) {
                for (int z = middle.z - SPAN; z <= middle.z + SPAN; z++) {
                    // What the chunk-load event does in play.
                    StandingColonies.notice(level, level.getChunk(x, z));
                    for (BlockPos pos : ColonyIntegration.taggedHuts(level.getChunk(x, z))) {
                        final ColonyIntegration.Dormant what = ColonyIntegration.dormant(level, pos);
                        if (what != ColonyIntegration.Dormant.NO) {
                            found.put(pos, what);
                            townHall |= what == ColonyIntegration.Dormant.TOWN_HALL;
                        }
                    }
                }
            }
            if (townHall) {
                return found;
            }
            StandingColonies.clear();
        }
        return null;
    }

    // The village's own test for ground it may stand on (EmptyColonyStructure.isFeatureChunk):
    // dry at the chunk's corner, and below y 200. Asked of the generator, so nothing is loaded.
    private static boolean land(ServerLevel level, ChunkPos chunk) {
        final ChunkGenerator generator = level.getChunkSource().getGenerator();
        final RandomState random = level.getChunkSource().randomState();
        final int x = chunk.getMinBlockX();
        final int z = chunk.getMinBlockZ();
        final int top = generator.getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, random);
        final NoiseColumn column = generator.getBaseColumn(x, z, level, random);
        return top < 200 && column.getBlock(top).getFluidState().isEmpty();
    }
}
