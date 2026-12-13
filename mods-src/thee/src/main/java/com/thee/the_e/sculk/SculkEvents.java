package com.thee.the_e.sculk;

import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

// Where the Sculk touches the running game. Four hooks, all of them cheap.
//
// Registered from theE's constructor. Kept in one class rather than scattered across the
// services they call so that the full list of things the Sculk reacts to is readable in one
// place — this is the part of the system most likely to be blamed for a performance problem, so
// the cost of each hook is written next to it.
public final class SculkEvents {

    private SculkEvents() {
    }

    // ---- discovery: free ------------------------------------------------------------
    //
    // Reads structure starts that are already in memory because the chunk just loaded, and
    // does nothing at all for the overwhelming majority of chunks, which contain no structure
    // start. Also places the Heart, which is the one moment the Sculk writes a block.
    @SubscribeEvent
    public static void onChunkLoad(final ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!SculkSwitch.enabled()) {
            return;
        }
        final ChunkAccess chunk = event.getChunk();
        if (!(chunk instanceof LevelChunk)) {
            // A proto-chunk is still being generated; its starts are not final and writing a
            // block into it is not safe.
            return;
        }
        SculkService.onChunkLoad(level, chunk);
        placeHearts(level, chunk);
        // Queued, not converted here: a load event is the wrong place to spend a
        // few hundred block writes. SculkTerrain.tick drains it against a budget.
        SculkTerrain.onChunkLoad(level, chunk.getPos());
        // And the other way: ground a dead city once held is put right as it loads (1.71.0).
        SculkRecession.onChunkLoad(level, chunk.getPos());
    }

    // Puts a Heart at the centre of every live node whose city sits in this chunk.
    //
    // LAZY DECORATION, WHICH IS SCULK.md'S RULE FOR EVERY BLOCK THIS SYSTEM PLACES: *"blocks
    // are only ever cosmetic decoration placed lazily in chunks a player is already standing
    // in"* and *"Block placement: loaded chunks only."* A node 30,000 blocks out has no Heart
    // in the world until somebody goes there, and that costs nothing and changes nothing —
    // the node's mass has been growing the whole time as arithmetic.
    //
    // ONE BLOCK, not a decoration pass. Veins, sculk spread and the rest of the cosmetic layer
    // are not built; the Heart is placed because it is not cosmetic at all — it is the only
    // thing an assault can aim at.
    private static void placeHearts(final ServerLevel level, final ChunkAccess chunk) {
        final SculkData data = SculkData.get(level.getServer());
        if (data.all().isEmpty()) {
            return;
        }
        for (SculkNode node : data.in(level.dimension())) {
            if (node.dormant() || !new net.minecraft.world.level.ChunkPos(node.pos())
                    .equals(chunk.getPos())) {
                continue;
            }
            final BlockPos pos = node.pos();
            final BlockState current = level.getBlockState(pos);
            if (current.is(SculkBlocks.SCULK_HEART.get())) {
                continue;
            }
            level.setBlockAndUpdate(pos, SculkBlocks.SCULK_HEART.get().defaultBlockState());
            theE.LOGGER.debug("[{}] sculk: placed heart for {}", theE.MODID, node.describe());
        }
    }

    // ---- the assault: one map lookup per click on a Heart ---------------------------
    //
    // The Heart is unbreakable (see SculkBlocks), so a left click would otherwise do nothing
    // forever. Cancelled so vanilla does not run its mining animation against a block that is
    // never going to break, and because the strike has already been applied.
    @SubscribeEvent
    public static void onLeftClick(final PlayerInteractEvent.LeftClickBlock event) {
        if (!(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!SculkSwitch.enabled()
                || !level.getBlockState(event.getPos()).is(SculkBlocks.SCULK_HEART.get())) {
            return;
        }
        event.setCanceled(true);
        // Shielded while any of its Anchors stands (SculkAnchors, 1.72.0).
        final SculkNode node = SculkData.get(level.getServer()).at(level.dimension(), event.getPos());
        if (node != null && !node.dormant() && SculkAnchors.shielded(level, node)) {
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("The Heart is shielded. "
                    + SculkAnchors.standing(level, node) + " Anchors stand; they must all fall together."), true);
            return;
        }
        final long removed = SculkService.strike(level, event.getPos(), player);
        if (removed <= 0L) {
            // A Heart with no live node behind it: stale decoration from a node that was
            // killed while this chunk was unloaded. Cleared rather than left as a monument to
            // something that is not there.
            level.removeBlock(event.getPos(), false);
        }
    }

    // ---- feeding: one distance test per death ---------------------------------------
    @SubscribeEvent
    public static void onDeath(final LivingDeathEvent event) {
        final LivingEntity dead = event.getEntity();
        if (!SculkSwitch.enabled() || dead.level().isClientSide()
                || !(dead.level() instanceof ServerLevel level)) {
            return;
        }
        SculkService.onDeath(level, dead);
    }

    // ---- being cut back: one lookup per sculk block broken --------------------------
    @SubscribeEvent
    public static void onBreak(final BlockEvent.BreakEvent event) {
        if (!SculkSwitch.enabled() || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        SculkService.onSculkBroken(level, event.getPos(), event.getState());
    }

    // ---- growth: O(nodes) every few minutes ----------------------------------------
    @SubscribeEvent
    public static void onServerTick(final ServerTickEvent.Post event) {
        if (!SculkSwitch.enabled()) {
            return;
        }
        SculkService.tick(event.getServer());
        // ---- invasions: one pass per in-game day over nodes x settlements -----------
        //
        // What an EMPIRE's border gets instead of an ordinary raid. Both lists are short
        // and the pass is arithmetic; the only expensive moment is the spawn burst when
        // an invasion actually fires. See SculkInvasion.
        SculkInvasion.tick(event.getServer());
        // ---- the bloom: a few seeds per pass, near players only ---------------------
        //
        // What makes the ground match the map. Bounded by `seeds_per_pass` however many
        // players and cities there are. See SculkBloom.
        SculkBloom.tick(event.getServer());
    }
}
