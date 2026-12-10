package com.gonk.atlas.server;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

// Who got somewhere first, and the portals the continent card counts (#18).
//
// Discovery: once a second each player in the overworld standing on land (on the ground or riding
// something - flying over does not count) is checked against the region and continent there. The
// first player to do so becomes its finder, may rename it from the map, and is told so in chat.
// Everyone online gets the changed infos, so "Discovered by" appears on their cards at once.
//
// Portals: an overworld Nether portal is recorded when it is lit, or when a player comes out of
// one into the overworld (which also catches the portals the game builds for arrivals). Broken
// ones are pruned when they are next counted with their chunk loaded.
public final class Discovery {
    private Discovery() {
    }

    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.tickCount % 20 != 0
                || player.isSpectator() || player.level().dimension() != Level.OVERWORLD
                || !(player.onGround() || player.isPassenger() || player.isInWater()
                        || com.gonk.atlas.effects.HookFollow.aboard(player))) {
            return;
        }
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return;
        }
        final AtlasGeometry.Sample s = g.sample(player.getX(), player.getZ());
        if (!s.land()) {
            sea(player, g, s);
            return;
        }
        if (!player.onGround() && !player.isPassenger()) {
            return;
        }
        Explorer.land(player, s);
        final AtlasNames names = AtlasNames.get(player.server);
        final AtlasNames.Finder me = new AtlasNames.Finder(player.getUUID(), player.getGameProfile().getName());
        final boolean continent = names.findContinent(s.plate().i(), s.plate().j(), me);
        final boolean region = names.findRegion(s.plate().i(), s.plate().j(), s.region(), me);
        if (!continent && !region) {
            return;
        }
        if (region) {
            Explorer.firstRegion(player);
        }
        if (continent) {
            Explorer.firstContinent(player);
        }
        final var info = Renames.pushPlate(player.server, s.plate(), continent ? -1 : s.region());
        final var here = RegionInfoService.info(player.server, s.plate(), s.region());
        final String what = continent && region ? here.name() + " and the continent of " + here.continent()
                : continent ? "the continent of " + info.continent() : here.name();
        player.sendSystemMessage(Component.literal("You are the first to set foot in " + what
                + ". Open your world map and click the name on its card to rename it.")
                .withStyle(ChatFormatting.GOLD));
    }

    // Seas (#58): the first player on the water there - in a boat, swimming, or aboard a ship,
    // submarine or airship (#59) - finds it.
    private static void sea(ServerPlayer player, AtlasGeometry g, AtlasGeometry.Sample s) {
        if (!player.isPassenger() && !player.isInWater() && !com.gonk.atlas.effects.HookFollow.aboard(player)) {
            return;
        }
        final AtlasGeometry.Sea here = g.sea(player.getX(), player.getZ(), s);
        if (here != null) {
            Explorer.sea(player, here);
        }
        discoverSea(player, g, s);
    }

    // The player afloat at their position finds the sea there, if nobody has. True when they did.
    public static boolean discoverSea(ServerPlayer player, AtlasGeometry g, AtlasGeometry.Sample s) {
        final AtlasGeometry.Sea sea = g.sea(player.getX(), player.getZ(), s);
        if (sea == null || WorldgenState.seas() == null) {
            return false;
        }
        // The sea region's finder, and the ocean's (#87): whoever first sails into any part of it.
        final AtlasNames names = AtlasNames.get(player.server);
        final AtlasNames.Finder me = new AtlasNames.Finder(player.getUUID(), player.getGameProfile().getName());
        final boolean region = RegionInfoService.seaRegionFinder(player.server, sea) == null
                && names.findSeaRegion(sea.i(), sea.j(), me);
        boolean ocean = false;
        if (RegionInfoService.inOcean(g, sea)) {
            final AtlasGeometry.Sea root = g.bodies().root(sea);
            ocean = names.findSea(root.i(), root.j(), me);
        }
        if (!region && !ocean) {
            return false;
        }
        Explorer.firstSea(player);
        final var info = Renames.pushSea(player.server, sea);
        final String what = region && ocean ? info.name() + " and the " + info.continent()
                : ocean ? "the " + info.continent() : info.name();
        player.sendSystemMessage(Component.literal("You are the first to sail into " + what
                + ". Open your world map and click the name on its card to rename it.")
                .withStyle(ChatFormatting.AQUA));
        return true;
    }

    public static void onPortalLit(BlockEvent.PortalSpawnEvent event) {
        if (!event.isCanceled() && event.getLevel() instanceof ServerLevel level
                && level.dimension() == Level.OVERWORLD) {
            AtlasNames.get(level.getServer()).addPortal(event.getPos().asLong());
        }
    }

    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getTo() != Level.OVERWORLD || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        final ServerLevel level = player.serverLevel();
        final BlockPos at = player.blockPosition();
        for (BlockPos p : new BlockPos[] {at, at.above(), at.below()}) {
            if (level.getBlockState(p).is(Blocks.NETHER_PORTAL)) {
                AtlasNames.get(player.server).addPortal(p.asLong());
                return;
            }
        }
    }
}
