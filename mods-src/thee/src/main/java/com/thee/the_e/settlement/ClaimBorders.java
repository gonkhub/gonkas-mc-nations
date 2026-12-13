package com.thee.the_e.settlement;

import com.thee.the_e.market.MarketData;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

// WHAT REACHES INTO A CLAIM FROM OUTSIDE IT (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// A colony's guard (Minecolonies) and an outpost's (outpost/OutpostProtection) both judge a player
// by the block their hand is on. The claims audit found the ways round that which did the most
// damage, and the user's ruling (2026-12-13) was to close the worst of them and write the rest
// down as accepted. They are closed here and in the *ClaimMixin classes:
//
//   buckets          here. A bucket is emptied where the player is LOOKING, and NeoForge posts
//                    no placing event for it, so a player outside a claim could pour lava over
//                    its wall. Now the pour is put to every claim's own placing rule first.
//   Big Cannons      CannonClaims. Shells, autocannon rounds and shrapnel ask the mod's own
//                    ProjectileDamageEvent before they break a block; claimed ground says no.
//   fluids           mixin/FluidClaimMixin. Water and lava do not flow across a claim's border.
//   dispensers       mixin/DispenserClaimMixin. One outside a claim does nothing facing into it.
//   schematicannon   mixin/SchematicannonClaimMixin. Prints into a claim only from inside it.
//   contraptions     mixin/ContraptionClaimMixin. Glue cannot lift a claim's blocks into a
//                    contraption built outside it: assembly fails and says why.
//   moving breakers  mixin/BreakerClaimMixin and friends. Drills, saws, rollers and harvesters
//                    break a claim's blocks only on a contraption assembled inside that claim.
//                    A stationary drill or saw, only from inside it. A felled tree is cut at the
//                    border.
//   the nuke         mixin/NuclearExplosionClaimMixin. Alex's Caves' bomb carves nothing on
//                    claimed ground, wherever it went off.
//
// All of them answer to Claims.crosses, and to `claims.borders` in prices.json.
//
// ACCEPTED, NOT CLOSED: Simulated's physics assembler and Sable ships; a contraption setting down
// onto a claim's plants and torches; Effortless' remote building; area tools (Silent Gear
// hammers and sickles, Quark's hoe harvesting); a multi-block placement judged at its first
// block; pistons and mob griefing at a colony; Alex's Caves' burrowing arrow and cinder brick;
// DnDesires' Gatling breaker; Simulated's springs; the Wand of Symmetry; treephysics; explosions
// just outside a colony hurting the people in it.
public final class ClaimBorders {

    private ClaimBorders() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(ClaimBorders::onUseItem);
        if (ModList.get().isLoaded("createbigcannons")) {
            CannonClaims.register();
        }
    }

    // ---- buckets ---------------------------------------------------------------------------

    private static void onUseItem(final PlayerInteractEvent.RightClickItem event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !MarketData.config().claims().borders()
                || !(event.getItemStack().getItem() instanceof BucketItem bucket)) {
            return;
        }
        final Player player = event.getEntity();
        final boolean filling = bucket.content == Fluids.EMPTY;
        // The same look BucketItem.use takes: through fluids to the block for pouring, onto a
        // source for filling.
        final Vec3 eye = player.getEyePosition();
        final Vec3 end = eye.add(player.getViewVector(1.0F).scale(player.blockInteractionRange()));
        final BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                filling ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE, player));
        if (hit.getType() != HitResult.Type.BLOCK) {
            return;
        }
        BlockPos target = hit.getBlockPos();
        if (!filling && !(level.getBlockState(target).getBlock() instanceof LiquidBlockContainer)) {
            target = target.relative(hit.getDirection());
        }
        if (!Claims.covers(level, target)) {
            return;
        }
        // Asked as a placing, so each claim answers by its own rule - Minecolonies' ranks, an
        // outpost's trusted list, a deployer's standing - and says so to the player itself.
        if (EventHooks.onBlockPlace(player, BlockSnapshot.create(level.dimension(), level, target), hit.getDirection())) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
        }
    }
}
