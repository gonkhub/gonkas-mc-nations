package com.thee.the_e.sculk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Claims;
import com.thee.the_e.theE;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.neoforge.registries.DeferredBlock;

// THE HEART'S ANCHORS (thee 1.72.0, gonkhub/gonkas-mc-nations#118). Design: docs/HEART-FIGHT.md.
//
// The user's brief, 2026-12-13: a Heart must not be "something a solo player can easily just go
// and destroy ... We need to have some condition that needs fulfilling before the heart can be
// broken", and there should be "multiple valid ways" through, an airship's cannons included.
// Ruled the same day: "I approve the anchor system where they have to be destroyed at the same
// time. Give like a good second or so of window maybe more."
//
// So every living Heart has ANCHORS round it, four to eight by its stage, 40 to 88 blocks out,
// some above it and some below. While any Anchor stands the Heart is SHIELDED: a strike does
// nothing and says so. An Anchor can be mined, blown up, shelled or drilled out - any way at all
// - but one that falls alone REGROWS once the window (`sculk_terrain.anchor_window_ticks`, two
// seconds) has passed. Only when every Anchor falls inside one window does the shield drop, and
// it stays down for `sculk_terrain.shield_down_ticks` (five minutes). If the Heart still lives
// then, the Anchors regrow and it starts again.
//
// One player cannot be at five places eighty blocks apart inside two seconds. A team on a
// countdown can; so can a line of TNT, a contraption, or a volley from a ship's guns. Who does
// it is never asked - only whether they fell together.
//
// WHERE THEY ARE comes from the world seed and the Heart's position alone, so nothing is saved
// about them. What IS kept - which have fallen and when, and whether the shield is down - is held
// in memory only: a restart mid-fight puts the shield back up, which errs on the Heart's side.
public final class SculkAnchors {

    public static final DeferredBlock<AnchorBlock> BLOCK = theE.BLOCKS.registerBlock("sculk_anchor", AnchorBlock::new,
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN)
                    // Slow to mine by hand, easy to blow up: obsidian's hardness, stone's blast
                    // resistance, so cannons and TNT are a real way to bring one down.
                    .strength(40.0F, 6.0F)
                    .sound(SoundType.SCULK_SHRIEKER)
                    .lightLevel(state -> 10)
                    .pushReaction(PushReaction.BLOCK)
                    .noLootTable());

    private static final int MIN_BLOCKS = 40;
    private static final int MAX_BLOCKS = 88;
    private static final long REGROW_CHECK_TICKS = 20L;

    private static final class State {
        final Map<Integer, Long> fallen = new HashMap<>();
        long shieldDownUntil = Long.MIN_VALUE;
    }

    private static final Map<BlockPos, State> states = new HashMap<>();

    private SculkAnchors() {
    }

    public static void init() {
    }

    public static void reset() {
        states.clear();
    }

    // ---- where they stand -------------------------------------------------------------------

    public static int count(SculkNode node) {
        return switch (Math.max(1, SculkService.stage(node))) {
            case 1 -> 4;
            case 2 -> 5;
            case 3 -> 6;
            default -> 8;
        };
    }

    public static List<BlockPos> positions(long seed, SculkNode node) {
        final int n = count(node);
        final RandomSource random = RandomSource.create(HashCommon.mix(seed ^ node.pos().asLong()));
        final List<BlockPos> out = new ArrayList<>(n);
        final double turn = random.nextDouble() * Math.PI * 2.0D;
        for (int i = 0; i < n; i++) {
            final double angle = turn + Math.PI * 2.0D * (i + (random.nextDouble() - 0.5D) * 0.5D) / n;
            final double reach = MIN_BLOCKS + random.nextDouble() * (MAX_BLOCKS - MIN_BLOCKS);
            final int dy = random.nextInt(19) - 6;
            out.add(node.pos().offset((int) Math.round(Math.cos(angle) * reach), dy,
                    (int) Math.round(Math.sin(angle) * reach)));
        }
        return out;
    }

    // ---- the shield ---------------------------------------------------------------------------

    public static boolean shielded(ServerLevel level, SculkNode node) {
        final State state = states.get(node.pos());
        return state == null || state.shieldDownUntil < level.getGameTime();
    }

    // How many of a node's Anchors are standing, for the message a struck shield gives.
    public static int standing(ServerLevel level, SculkNode node) {
        final State state = states.get(node.pos());
        return count(node) - (state == null ? 0 : state.fallen.size());
    }

    // An Anchor block left the world, by whatever means. Called from AnchorBlock.onRemove.
    static void removed(ServerLevel level, BlockPos pos) {
        fell(level, pos, level.getGameTime());
    }

    // The whole rule, with the time passed in so the test can step it.
    public static void fell(ServerLevel level, BlockPos pos, long now) {
        final SculkData data = SculkData.get(level.getServer());
        for (SculkNode node : data.in(level.dimension())) {
            if (node.dormant() || node.pos().distManhattan(pos) > MAX_BLOCKS * 3) {
                continue;
            }
            final int index = positions(level.getSeed(), node).indexOf(pos);
            if (index < 0) {
                continue;
            }
            final State state = states.computeIfAbsent(node.pos().immutable(), key -> new State());
            if (state.shieldDownUntil >= now) {
                return;
            }
            state.fallen.put(index, now);
            final int total = count(node);
            final long window = MarketData.config().sculkTerrain().anchorWindowTicks();
            final long oldest = state.fallen.values().stream().mapToLong(Long::longValue).min().orElse(now);
            if (state.fallen.size() >= total && now - oldest <= window) {
                state.shieldDownUntil = now + MarketData.config().sculkTerrain().shieldDownTicks();
                tell(level, node, Component.literal("The Heart's shield is down! Strike it now."));
                level.playSound(null, node.pos(), SoundEvents.WARDEN_ROAR, SoundSource.HOSTILE, 4.0F, 0.6F);
                theE.LOGGER.info("[{}] sculk: shield down at {}", theE.MODID, node.describe());
            } else {
                tell(level, node, Component.literal("An Anchor falls (" + state.fallen.size() + " of " + total
                        + "). They must all fall within " + window / 20.0D + " seconds of each other."));
            }
            return;
        }
    }

    private static void tell(ServerLevel level, SculkNode node, Component message) {
        for (ServerPlayer player : level.players()) {
            if (player.blockPosition().distSqr(node.pos()) <= (MAX_BLOCKS + 64) * (MAX_BLOCKS + 64)) {
                player.displayClientMessage(message, true);
            }
        }
    }

    // ---- regrowing ----------------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        if (!SculkSwitch.enabled() || server.overworld().getGameTime() % REGROW_CHECK_TICKS != 0L) {
            return;
        }
        final SculkData data = SculkData.get(server);
        for (ServerLevel level : server.getAllLevels()) {
            if (level.players().isEmpty()) {
                continue;
            }
            for (SculkNode node : data.in(level.dimension())) {
                if (node.dormant()) {
                    states.remove(node.pos());
                    continue;
                }
                boolean near = false;
                for (ServerPlayer player : level.players()) {
                    if (player.blockPosition().distSqr(node.pos()) <= 256 * 256) {
                        near = true;
                        break;
                    }
                }
                if (near) {
                    regrow(level, node, level.getGameTime());
                }
            }
        }
    }

    // Puts back every Anchor that should be standing and is not, in loaded chunks. Returns how
    // many it placed.
    public static int regrow(ServerLevel level, SculkNode node, long now) {
        final State state = states.get(node.pos());
        if (state != null && state.shieldDownUntil >= now) {
            return 0;
        }
        final long window = MarketData.config().sculkTerrain().anchorWindowTicks();
        if (state != null) {
            if (state.shieldDownUntil != Long.MIN_VALUE) {
                // The shield's time ran out with the Heart alive: all of them come back.
                state.shieldDownUntil = Long.MIN_VALUE;
                state.fallen.clear();
            }
            state.fallen.values().removeIf(at -> now - at > window);
        }
        int placed = 0;
        final List<BlockPos> spots = positions(level.getSeed(), node);
        for (int i = 0; i < spots.size(); i++) {
            final BlockPos spot = spots.get(i);
            if (state != null && state.fallen.containsKey(i) || !level.isLoaded(spot)) {
                continue;
            }
            final BlockState there = level.getBlockState(spot);
            if (there.is(BLOCK.get()) || there.is(Blocks.BEDROCK) || there.is(SculkBlocks.SCULK_HEART.get())
                    || Claims.covers(level, spot)) {
                continue;
            }
            level.setBlock(spot, BLOCK.get().defaultBlockState(), Block.UPDATE_ALL);
            placed++;
        }
        return placed;
    }

    // ---- the block -------------------------------------------------------------------------------

    public static final class AnchorBlock extends Block {

        public AnchorBlock(Properties properties) {
            super(properties);
        }

        @Override
        protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
            if (!replacement.is(this) && level instanceof ServerLevel server) {
                removed(server, pos);
            }
            super.onRemove(state, level, pos, replacement, moved);
        }
    }

    // NO BLOCK ITEM, as with the Heart: an Anchor exists only because a Heart put it there.
}
