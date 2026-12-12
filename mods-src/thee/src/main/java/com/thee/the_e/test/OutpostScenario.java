package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.outpost.Outpost;
import com.thee.the_e.outpost.OutpostData;
import com.thee.the_e.outpost.Outposts;
import com.thee.the_e.settlement.Claims;
import com.thee.the_e.settlement.Settlement;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

// THE OUTPOST (thee 1.72.0, gonkhub/gonkas-mc-nations#116), with money on.
//
// No player is needed for any of this, which is why the rules live in Outposts and OutpostData
// rather than in the event that calls them:
//   - the first outpost is free and each one after costs a step more
//   - an outpost may not stand in a colony, within the spacing of one, or within it of another
//     outpost, and may stand beyond it
//   - the claim is the chunk the block is in and two chunks every way, and no further
//   - that ground counts as claimed: fire is kept off it, and the Sculk keeps its distance
//   - an explosion breaks nothing inside it and still breaks what is outside
//   - the owner and the people they name may build there, and nobody else
//   - taking the block out of the world ends the outpost
//   - an outpost survives a save
//   - a new colony is held to the same spacing, from colonies and from outposts
// What needs a body in the world - a stranger's pickaxe, a piston, a bucket - is not covered here.
final class OutpostScenario {

    private OutpostScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final ServerLevel level = server.overworld();
        final OutpostData data = OutpostData.get(server);
        final TestFixtures.Fixture fixture = TestFixtures.settlement(server, null, "Outpost", 0, null, 0);
        if (fixture == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement colony = fixture.settlement();
        final var config = MarketData.config().claims();
        final int spacing = config.outpostSpacingBlocks();
        final int radius = OutpostData.radiusChunks();
        final UUID owner = UUID.randomUUID();
        final UUID friend = UUID.randomUUID();
        final UUID stranger = UUID.randomUUID();
        final var dim = level.dimension();
        // Well clear of the fixture colony and of anything a run before this one left.
        final BlockPos spawn = level.getSharedSpawnPos();
        final BlockPos first = new BlockPos(spawn.getX() + 4 * spacing, Math.min(level.getMaxBuildHeight() - 12, 200),
                spawn.getZ() + 4 * spacing);
        final List<Outpost> made = new ArrayList<>();
        final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            // ---- the price ----
            report.equal("a player's first outpost is free", 0L, Outposts.price(server, owner));
            final Outposts.Check clear = Outposts.check(server, owner, dim, first);
            if (!report.check("open country far from everything takes one", clear.ok(), "check=" + clear)) {
                return;
            }
            final Outpost one = Outposts.found(server, owner, "Tester", dim, first);
            made.add(one);
            report.equal("the second costs one step", config.outpostPriceStep(), Outposts.price(server, owner));
            made.add(Outposts.found(server, owner, "Tester", dim, first.offset(4 * spacing, 0, 0)));
            report.equal("the third costs two", 2L * config.outpostPriceStep(), Outposts.price(server, owner));
            report.equal("and somebody else's first is still free", 0L, Outposts.price(server, stranger));

            // ---- spacing ----
            report.equal("another outpost inside the spacing is refused", Outposts.Refusal.NEAR_AN_OUTPOST,
                    Outposts.check(server, stranger, dim, first.offset(spacing - 12, 0, 0)).refusal());
            report.check("one beyond it is not", Outposts.check(server, stranger, dim, first.offset(0, 0, spacing + 12)).ok(),
                    "");
            report.equal("an outpost in a colony is refused", Outposts.Refusal.IN_A_COLONY,
                    Outposts.check(server, stranger, dim, colony.center()).refusal());
            report.equal("and one within the spacing of its borders", Outposts.Refusal.NEAR_A_COLONY,
                    Outposts.check(server, stranger, dim, colony.center().offset(0, 0, -(48 + spacing - 12))).refusal());
            report.check("and one beyond that is not",
                    Outposts.check(server, stranger, dim, colony.center().offset(0, 0, -(48 + spacing + 12))).ok(), "");
            report.check("the nearest outpost can be asked for", Outposts.within(server, dim, first.offset(30, 0, 0),
                    spacing) == data.byId(one.id()), "");

            // ---- the same rule for a new colony ----
            final int claim = MarketData.config().tiers().radiusFor(1) * 16 + 8;
            report.check("a colony may not be founded beside an outpost",
                    Outposts.refuseColony(server, dim, first.offset(claim + spacing - 12, 0, 0)) != null, "");
            report.check("or with its borders inside the spacing of another colony's",
                    Outposts.refuseColony(server, dim, colony.center().offset(48 + claim + spacing - 12, 0, 0)) != null,
                    "");
            report.check("and may be founded beyond both", Outposts.refuseColony(server, dim,
                    colony.center().offset(48 + claim + spacing + 12, 0, 0)) == null, "said: "
                            + Outposts.refuseColony(server, dim, colony.center().offset(48 + claim + spacing + 12, 0, 0)));

            // ---- the claim ----
            final int cx = first.getX() >> 4;
            final int cz = first.getZ() >> 4;
            report.check("the claim reaches " + radius + " chunks every way",
                    data.covering(dim, cx + radius, cz - radius) != null && data.covering(dim, cx - radius, cz + radius) != null,
                    "");
            report.check("and no further", data.covering(dim, cx + radius + 1, cz) == null
                    && data.covering(dim, cx, cz - radius - 1) == null, "");
            report.check("it is claimed ground", Claims.covers(level, first) && Claims.fireproof(level, first), "");
            report.check("which the Sculk keeps a chunk away from",
                    Claims.near(level, first.offset((radius + 1) * 16, 0, 0), 16)
                            && !Claims.near(level, first.offset((radius + 3) * 16, 0, 0), 16), "");
            report.check("not in another dimension", data.covering(Level.NETHER, first) == null, "");

            // ---- who may build ----
            report.check("the owner may build there and a stranger may not",
                    one.welcomes(owner) && !one.welcomes(stranger), "");
            data.put(one.withTrusted(List.of(friend)));
            report.check("somebody the owner names may", data.byId(one.id()).welcomes(friend)
                    && !data.byId(one.id()).welcomes(stranger), "");

            // ---- an explosion ----
            final BlockPos inside = first.offset(6, 0, 0);
            final BlockPos outside = first.offset((radius + 2) * 16, 0, 0);
            for (BlockPos pos : List.of(inside, outside, first)) {
                before.put(pos, level.getBlockState(pos));
            }
            level.setBlock(inside, Blocks.GLASS.defaultBlockState(), 3);
            level.setBlock(outside, Blocks.GLASS.defaultBlockState(), 3);
            level.explode(null, inside.getX() + 1.5D, inside.getY() + 0.5D, inside.getZ() + 0.5D, 4.0F,
                    Level.ExplosionInteraction.TNT);
            level.explode(null, outside.getX() + 1.5D, outside.getY() + 0.5D, outside.getZ() + 0.5D, 4.0F,
                    Level.ExplosionInteraction.TNT);
            report.check("an explosion breaks nothing inside the claim", level.getBlockState(inside).is(Blocks.GLASS),
                    "inside=" + level.getBlockState(inside));
            report.check("and still breaks what is outside it", !level.getBlockState(outside).is(Blocks.GLASS),
                    "outside=" + level.getBlockState(outside));

            // ---- the block ----
            level.setBlock(first, Outposts.BLOCK.get().defaultBlockState(), 3);
            report.check("the outpost is where its block is", data.at(dim, first) != null, "");
            level.removeBlock(first, false);
            report.check("and taking the block out of the world ends it", data.at(dim, first) == null
                    && data.covering(dim, cx, cz) == null, "");
            report.equal("so the owner's next one costs a step less", config.outpostPriceStep(),
                    Outposts.price(server, owner));

            // ---- a save ----
            final Outpost kept = new Outpost(UUID.randomUUID(), owner, "Tester", dim, first, 42L, List.of(friend));
            final Outpost back = Outpost.CODEC.encodeStart(NbtOps.INSTANCE, kept).result()
                    .flatMap(tag -> Outpost.CODEC.parse(NbtOps.INSTANCE, tag).result()).orElse(null);
            report.equal("an outpost survives a save", kept, back);
        } finally {
            for (Outpost outpost : made) {
                data.remove(outpost.id());
            }
            before.forEach((pos, state) -> level.setBlock(pos, state, 3));
        }
    }
}
