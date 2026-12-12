package com.thee.the_e.outpost;

import java.util.List;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.ClaimService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;

// THE OUTPOST (thee 1.72.0, gonkhub/gonkas-mc-nations#116): one block any player can place, that
// claims the ground round it.
//
// The user's rulings, 2026-12-12:
//   - NO CAP, A RISING PRICE. The first is free; each one after costs `outpost_price_step` spurs
//     for every outpost the player already holds. Paid from their own coins as the block goes
//     down, to nobody - it is a sink.
//   - 512 BLOCKS FROM ANY OTHER OUTPOST AND FROM ANY COLONY'S BORDERS (`outpost_spacing_blocks`).
//     The cap that stops a trade road being lined with them is the ground itself.
//   - THE CLAIM IS 5x5 CHUNKS about the chunk the block stands in (`outpost_radius_chunks`).
//   - RELAY AND CLAIM ONLY. It has no store and sells nothing. Its owner sells at a colony's
//     counter like anybody.
//
// WHAT THE CLAIM STOPS is OutpostProtection for hands, pistons and explosions, and
// settlement.Claims for everything written against "claimed ground" - fire today, the Sculk
// when it is switched on. An outpost is added to Claims.covers and inherits both.
//
// NOT HERE YET: the outpost as a stop on the trade network. This is the claim and the place on
// the map.
public final class Outposts {

    public static final DeferredBlock<OutpostBlock> BLOCK = theE.BLOCKS.registerBlock("outpost", OutpostBlock::new,
            BlockBehaviour.Properties.ofFullCopy(Blocks.LODESTONE)
                    // Not to be shoved over a border by a piston, or carried off on a contraption.
                    .pushReaction(PushReaction.BLOCK)
                    .explosionResistance(1_200.0F));

    public static final DeferredItem<BlockItem> ITEM = theE.ITEMS.registerSimpleBlockItem(BLOCK);

    public enum Refusal {
        OK,
        // Placed by a machine. An outpost is somebody's, and a deployer is nobody.
        NOT_BY_HAND,
        IN_A_COLONY,
        NEAR_A_COLONY,
        NEAR_AN_OUTPOST,
        CANNOT_PAY
    }

    // `price` is what it will cost; `near` and `distance` say what is too close, when something is.
    public record Check(Refusal refusal, long price, String near, int distance) {
        public boolean ok() {
            return refusal == Refusal.OK;
        }
    }

    private Outposts() {
    }

    // Forces class initialization so the DeferredRegister entries above exist before the registry
    // events fire. Called from the mod constructor.
    public static void init() {
    }

    public static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(ITEM);
        }
    }

    // What this player's NEXT outpost costs: nothing for the first, then a step for each one
    // they hold. Nothing at all while money is switched off.
    public static long price(MinecraftServer server, UUID owner) {
        if (!Economy.enabled()) {
            return 0L;
        }
        return Math.max(0L, MarketData.config().claims().outpostPriceStep()) * OutpostData.get(server).heldBy(owner);
    }

    // May an outpost go here, and what would it cost this player? Does not ask whether they can
    // pay: that is the last thing found out, as the money is taken.
    public static Check check(MinecraftServer server, UUID owner, ResourceKey<Level> dimension, BlockPos pos) {
        final MarketConfig.Claims config = MarketData.config().claims();
        final int spacing = Math.max(0, config.outpostSpacingBlocks());
        final long price = price(server, owner);

        String nearest = "";
        double nearestBy = Double.MAX_VALUE;
        for (ColonySquare colony : colonies(server)) {
            if (colony.dimension() != dimension) {
                continue;
            }
            final double away = colony.distanceTo(pos);
            if (away < nearestBy) {
                nearestBy = away;
                nearest = colony.name();
            }
        }
        if (nearestBy <= 0.0D) {
            return new Check(Refusal.IN_A_COLONY, price, nearest, 0);
        }
        if (nearestBy < spacing) {
            return new Check(Refusal.NEAR_A_COLONY, price, nearest, (int) nearestBy);
        }
        for (Outpost other : OutpostData.get(server).all()) {
            if (other.dimension() != dimension) {
                continue;
            }
            final double away = Math.hypot(other.pos().getX() - pos.getX(), other.pos().getZ() - pos.getZ());
            if (away < spacing) {
                return new Check(Refusal.NEAR_AN_OUTPOST, price, other.ownerName(), (int) away);
            }
        }
        return new Check(Refusal.OK, price, "", 0);
    }

    // The nearest outpost within `blocks` of here, or null. For anything else that has to keep
    // its distance from one - a new colony's town hall, above all.
    @org.jetbrains.annotations.Nullable
    public static Outpost within(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos, double blocks) {
        Outpost nearest = null;
        double nearestBy = blocks;
        for (Outpost outpost : OutpostData.get(server).all()) {
            if (outpost.dimension() != dimension) {
                continue;
            }
            final double away = Math.hypot(outpost.pos().getX() - pos.getX(), outpost.pos().getZ() - pos.getZ());
            if (away < nearestBy) {
                nearestBy = away;
                nearest = outpost;
            }
        }
        return nearest;
    }

    // THE SAME RULE, PASSED TO COLONIES (the user's ruling, 2026-12-12): a new colony's borders
    // may not come within the spacing of another colony's borders, or of an outpost. Null when a
    // town hall may be founded here; otherwise what to tell the founder.
    //
    // Minecolonies has a rule of its own (`minColonyDistance`), and it measures town hall to town
    // hall. Borders are what the ruling is about, and a colony's borders move as it grows, so a
    // centre-to-centre figure is either too tight beside a large colony or too loose beside a
    // small one. This asks about the borders the new colony would start with.
    @org.jetbrains.annotations.Nullable
    public static String refuseColony(MinecraftServer server, ResourceKey<Level> dimension, BlockPos townHall) {
        final int spacing = Math.max(0, MarketData.config().claims().outpostSpacingBlocks());
        // What a town hall claims the day it is founded: level 1's radius.
        final int own = Math.max(0, MarketData.config().tiers().radiusFor(1)) * 16 + 8;
        for (ColonySquare colony : colonies(server)) {
            if (colony.dimension() != dimension) {
                continue;
            }
            final double dx = Math.max(0, Math.abs(townHall.getX() - colony.centre().getX()) - colony.radius() - own);
            final double dz = Math.max(0, Math.abs(townHall.getZ() - colony.centre().getZ()) - colony.radius() - own);
            final double gap = Math.hypot(dx, dz);
            if (gap < spacing) {
                return "Too near " + colony.name() + ": your borders would be " + (int) gap
                        + " blocks from theirs, and colonies stand " + spacing + " apart";
            }
        }
        final ColonySquare founded = new ColonySquare("", dimension, townHall, own);
        for (Outpost outpost : OutpostData.get(server).all()) {
            if (outpost.dimension() != dimension) {
                continue;
            }
            final double gap = founded.distanceTo(outpost.pos());
            if (gap < spacing) {
                return "Too near " + outpost.ownerName() + "'s outpost: your borders would be " + (int) gap
                        + " blocks from it, and a colony stands " + spacing + " from an outpost";
            }
        }
        return null;
    }

    // Records a new outpost. The caller has checked it and taken the money.
    public static Outpost found(MinecraftServer server, UUID owner, String ownerName, ResourceKey<Level> dimension,
            BlockPos pos) {
        final Outpost outpost = new Outpost(UUID.randomUUID(), owner, ownerName, dimension, pos.immutable(),
                server.overworld().getGameTime(), List.of());
        OutpostData.get(server).put(outpost);
        theE.LOGGER.info("[{}] outpost founded by {} at {} in {}", theE.MODID, ownerName, pos.toShortString(),
                dimension.location());
        return outpost;
    }

    // The block is gone, so the outpost is.
    public static void lost(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos) {
        final OutpostData data = OutpostData.get(server);
        final Outpost outpost = data.at(dimension, pos);
        if (outpost != null && data.remove(outpost.id())) {
            theE.LOGGER.info("[{}] outpost of {} at {} in {} is gone", theE.MODID, outpost.ownerName(),
                    pos.toShortString(), dimension.location());
        }
    }

    // What to tell a player whose outpost was refused.
    public static String explain(Check check) {
        final int spacing = MarketData.config().claims().outpostSpacingBlocks();
        return switch (check.refusal()) {
            case OK -> "";
            case NOT_BY_HAND -> "An outpost has to be placed by hand";
            case IN_A_COLONY -> "This is " + check.near() + "'s ground. An outpost goes " + spacing
                    + " blocks or more from a colony";
            case NEAR_A_COLONY -> "Too near " + check.near() + ": its border is " + check.distance()
                    + " blocks away and an outpost needs " + spacing;
            case NEAR_AN_OUTPOST -> "Too near " + check.near() + "'s outpost: it is " + check.distance()
                    + " blocks away and outposts stand " + spacing + " apart";
            case CANNOT_PAY -> "Your next outpost costs " + check.price() + " spurs";
        };
    }

    // A colony's borders as a square about its centre, the way the trade map draws them.
    private record ColonySquare(String name, ResourceKey<Level> dimension, BlockPos centre, int radius) {
        // Blocks from `pos` to the nearest edge; zero inside.
        double distanceTo(BlockPos pos) {
            final double dx = Math.max(0, Math.abs(pos.getX() - centre.getX()) - radius);
            final double dz = Math.max(0, Math.abs(pos.getZ() - centre.getZ()) - radius);
            return Math.hypot(dx, dz);
        }
    }

    // Every colony, read from Minecolonies itself so one with no caravan station still counts.
    // Without Minecolonies (the test rig) the settlement records stand in for them.
    private static List<ColonySquare> colonies(MinecraftServer server) {
        final List<ColonySquare> out = new java.util.ArrayList<>();
        if (ColonyIntegration.isAvailable()) {
            for (ColonyIntegration.ColonyRef ref : ColonyIntegration.allColonies()) {
                final BlockPos centre = ColonyIntegration.center(ref);
                if (centre != null) {
                    final String name = ColonyIntegration.nameOf(server, ref);
                    out.add(new ColonySquare(name == null ? "a colony" : name, ref.dimension(), centre,
                            ClaimService.radiusBlocks(ref.id(), ref.dimension())));
                }
            }
            return out;
        }
        for (Settlement settlement : SettlementData.get(server).all()) {
            out.add(new ColonySquare(settlement.name(), settlement.dimension(), settlement.center(), 48));
        }
        return out;
    }
}
