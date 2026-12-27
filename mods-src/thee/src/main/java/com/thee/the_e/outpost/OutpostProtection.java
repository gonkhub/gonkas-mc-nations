package com.thee.the_e.outpost;

import com.thee.the_e.market.NumismaticsIntegration;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.EntityMobGriefingEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;

// WHAT AN OUTPOST'S CLAIM STOPS (thee 1.72.0, gonkhub/gonkas-mc-nations#116).
//
// A colony's ground is guarded by Minecolonies. An outpost is not a colony and gets none of that,
// so everything a claim is supposed to mean has to be said here, or the thing that protects a
// statue stops hands and not TNT:
//
//   hands        breaking, placing, using a block, punching one, trampling a field
//   what is in it attacking or using anything that is not a monster or a player: an animal, a
//                boat, an item frame, an armour stand
//   explosions   no block inside a claim is broken by one, whatever set it off. Players and
//                mobs caught in it are hurt as anywhere
//   monsters     nothing hostile changes a block inside one
//   pistons      a piston outside the claim does not push into it or pull out of it
//   fire, Sculk  settlement.Claims, which counts an outpost's ground as claimed
//
// WHO MAY: the owner, the players the owner has named (`/outpost trust`), and operators. The
// block itself only its owner or an operator may break, and its owner only once its shelf and its
// bank are empty.
//
// A MACHINE IS JUDGED BY WHERE IT STANDS. Create's deployers act as a made-up player with no
// name on any list. Refusing them all would stop an owner's own machinery; allowing them all
// would let anybody park one against the border. So a machine may act inside a claim only when
// it is itself standing inside that same claim - which only the claim's own people could have
// arranged.
//
// WHAT REACHES IN FROM OUTSIDE - buckets, fluids, dispensers, Create's machines, Big Cannons
// shells, Alex's Caves' nuke - is settlement/ClaimBorders, for both kinds of claim (#110). What
// it leaves open, by the user's ruling to close the worst and accept the rest, is listed there.
public final class OutpostProtection {

    private OutpostProtection() {
    }

    public static void register() {
        // LOWEST for the placing of the outpost itself: it takes the player's money, so it goes
        // after everybody else who might refuse the block.
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, OutpostProtection::onPlace);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onBreak);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onLeftClickBlock);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onTrample);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onAttack);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onEntityInteract);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onEntityInteractAt);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onDetonate);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onMobGrief);
        NeoForge.EVENT_BUS.addListener(OutpostProtection::onPiston);
    }

    // The outpost whose ground this is, when `player` has no business on it; null when they may
    // go ahead (their own, one they are trusted at, nobody's, or they are an operator).
    @org.jetbrains.annotations.Nullable
    public static Outpost barred(Player player, LevelAccessor level, BlockPos pos) {
        if (!(level instanceof ServerLevel server)) {
            return null;
        }
        final OutpostData data = OutpostData.get(server.getServer());
        final Outpost outpost = data.covering(server.dimension(), pos);
        if (outpost == null || allowed(player, outpost, data, server.dimension())) {
            return null;
        }
        return outpost;
    }

    static boolean allowed(Player player, Outpost outpost, OutpostData data, ResourceKey<Level> dimension) {
        if (player instanceof FakePlayer) {
            return data.covering(dimension, player.blockPosition()) == outpost;
        }
        return outpost.welcomes(player.getUUID()) || player.hasPermissions(2);
    }

    private static void tell(Player player, Outpost outpost) {
        if (player instanceof ServerPlayer && !(player instanceof FakePlayer)) {
            player.displayClientMessage(Component.literal("This is " + outpost.ownerName() + "'s outpost"), true);
        }
    }

    // ---- placing: the outpost itself, and anything else on claimed ground --------------------

    private static void onPlace(final BlockEvent.EntityPlaceEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final Entity entity = event.getEntity();
        if (event.getPlacedBlock().is(Outposts.BLOCK.get())) {
            placeOutpost(event, level, entity);
            return;
        }
        if (entity instanceof Player player) {
            final Outpost barred = barred(player, level, event.getPos());
            if (barred != null) {
                event.setCanceled(true);
                tell(player, barred);
            }
        }
    }

    private static void placeOutpost(BlockEvent.EntityPlaceEvent event, ServerLevel level, Entity entity) {
        if (!(entity instanceof ServerPlayer player) || player instanceof FakePlayer) {
            event.setCanceled(true);
            return;
        }
        final Outposts.Check check = Outposts.check(level.getServer(), player.getUUID(), level.dimension(),
                event.getPos());
        if (!check.ok()) {
            event.setCanceled(true);
            player.displayClientMessage(Component.literal(Outposts.explain(check)), false);
            return;
        }
        if (check.price() > 0L && !NumismaticsIntegration.charge(player, check.price())) {
            event.setCanceled(true);
            player.displayClientMessage(Component.literal(Outposts.explain(new Outposts.Check(
                    Outposts.Refusal.CANNOT_PAY, check.price(), "", 0))
                    + ", and you are carrying " + NumismaticsIntegration.carried(player)), false);
            return;
        }
        com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.OUTPOST, check.price());
        Outposts.found(level.getServer(), player.getUUID(), player.getGameProfile().getName(), level.dimension(),
                event.getPos());
        final int side = OutpostData.radiusChunks() * 2 + 1;
        final long next = Outposts.price(level.getServer(), player.getUUID());
        player.displayClientMessage(Component.literal("Outpost founded"
                + (check.price() > 0L ? " for " + check.price() + " spurs" : "") + ". The " + side + "x" + side
                + " chunks around it are yours."
                + (next > 0L ? " Your next one costs " + next + " spurs." : "")), false);
    }

    // ---- hands ----------------------------------------------------------------------------

    private static void onBreak(final BlockEvent.BreakEvent event) {
        final Player player = event.getPlayer();
        if (!(event.getLevel() instanceof ServerLevel level) || player == null) {
            return;
        }
        final OutpostData data = OutpostData.get(level.getServer());
        final Outpost here = data.covering(level.dimension(), event.getPos());
        if (here == null) {
            return;
        }
        // The block itself: its owner's or an operator's to break, and nobody else's, trusted
        // or not.
        final boolean itself = event.getState().is(Outposts.BLOCK.get());
        final boolean may = itself
                ? !(player instanceof FakePlayer) && (here.owner().equals(player.getUUID()) || player.hasPermissions(2))
                : allowed(player, here, data, level.dimension());
        if (!may) {
            event.setCanceled(true);
            tell(player, here);
            return;
        }
        // Its owner may take it down, but not with goods on its shelf or spurs in its bank: both
        // would go with the block. An operator may, and is assumed to mean it.
        if (itself && !player.hasPermissions(2) && !Outposts.empty(level.getServer(), here)) {
            event.setCanceled(true);
            player.displayClientMessage(Component.literal(
                    "Empty this outpost first: collect what is on its shelf and withdraw its money"), false);
        }
    }

    private static void onRightClickBlock(final PlayerInteractEvent.RightClickBlock event) {
        final Outpost barred = barred(event.getEntity(), event.getLevel(), event.getPos());
        if (barred != null) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
            tell(event.getEntity(), barred);
        }
    }

    private static void onLeftClickBlock(final PlayerInteractEvent.LeftClickBlock event) {
        if (barred(event.getEntity(), event.getLevel(), event.getPos()) != null) {
            event.setCanceled(true);
        }
    }

    private static void onTrample(final BlockEvent.FarmlandTrampleEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final OutpostData data = OutpostData.get(level.getServer());
        final Outpost here = data.covering(level.dimension(), event.getPos());
        if (here == null) {
            return;
        }
        // A player with no business here, or any animal or monster: only the claim's own feet
        // flatten its fields.
        if (!(event.getEntity() instanceof Player player) || !allowed(player, here, data, level.dimension())) {
            event.setCanceled(true);
        }
    }

    // ---- what stands on it ---------------------------------------------------------------------

    // Monsters are anybody's to fight and players are not this rule's business. Everything else
    // on claimed ground - livestock, a boat, an item frame, an armour stand - is the owner's.
    private static boolean theirs(Entity target) {
        return !(target instanceof Enemy) && !(target instanceof Player);
    }

    private static void onAttack(final AttackEntityEvent event) {
        final Entity target = event.getTarget();
        if (theirs(target) && barred(event.getEntity(), target.level(), target.blockPosition()) != null) {
            event.setCanceled(true);
        }
    }

    private static void onEntityInteract(final PlayerInteractEvent.EntityInteract event) {
        final Entity target = event.getTarget();
        if (theirs(target) && barred(event.getEntity(), target.level(), target.blockPosition()) != null) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
        }
    }

    private static void onEntityInteractAt(final PlayerInteractEvent.EntityInteractSpecific event) {
        final Entity target = event.getTarget();
        if (theirs(target) && barred(event.getEntity(), target.level(), target.blockPosition()) != null) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.FAIL);
        }
    }

    // ---- explosions, monsters, pistons -------------------------------------------------------

    private static void onDetonate(final ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final OutpostData data = OutpostData.get(level.getServer());
        if (data.all().isEmpty()) {
            return;
        }
        event.getAffectedBlocks().removeIf(pos -> data.covering(level.dimension(), pos) != null);
    }

    private static void onMobGrief(final EntityMobGriefingEvent event) {
        final Entity entity = event.getEntity();
        if (entity instanceof Enemy && entity.level() instanceof ServerLevel level
                && OutpostData.get(level.getServer()).covering(level.dimension(), entity.blockPosition()) != null) {
            event.setCanGrief(false);
        }
    }

    // The most a piston moves is twelve blocks and its own head.
    private static final int PISTON_REACH = 13;

    private static void onPiston(final PistonEvent.Pre event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final OutpostData data = OutpostData.get(level.getServer());
        if (data.all().isEmpty()) {
            return;
        }
        final Outpost own = data.covering(level.dimension(), event.getPos());
        final Direction direction = event.getDirection();
        for (int step = 1; step <= PISTON_REACH; step++) {
            final Outpost there = data.covering(level.dimension(), event.getPos().relative(direction, step));
            if (there != null && there != own) {
                event.setCanceled(true);
                return;
            }
        }
    }
}
