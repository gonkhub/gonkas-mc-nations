package com.thee.the_e.test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.Mount;
import com.thee.the_e.caravan.Mounts;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.animal.horse.Donkey;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

// A caravan's horse, end to end, on a real entity (#7).
//
// The Stable half (which horse is standing in a Minecolonies Stable) needs Minecolonies and is
// left to the pack. Everything after that is here: a tamed, saddled donkey with a chest is
// measured, TAKEN out of the world into a Mount, shown again under a caravan with its bags
// intact, hidden again with a wound it took kept, killed in view (the caravan walks on), and
// finally stabled back where it came from.
//
// Built on a stone pad high over world spawn, in the always-loaded spawn chunks, and removed
// again afterwards, as caravan-walls does.
final class CaravanMountScenario {
    private CaravanMountScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final ServerLevel level = server.overworld();
        final SettlementData data = SettlementData.get(server);
        final BlockPos spawn = level.getSharedSpawnPos();
        final BlockPos home = new BlockPos(spawn.getX(), level.getMaxBuildHeight() - 24, spawn.getZ());
        final AABB area = new AABB(home).inflate(8.0D);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                level.setBlockAndUpdate(home.offset(dx, -1, dz), Blocks.STONE.defaultBlockState());
            }
        }
        Caravan caravan = null;
        try {
            caravan = check(server, level, data, report, home);
        } finally {
            if (caravan != null) {
                data.removeCaravan(caravan);
                Mounts.hide(server, caravan);
            }
            for (Entity entity : level.getEntitiesOfClass(Entity.class, area.inflate(0.0D, 64.0D, 0.0D),
                    e -> e instanceof AbstractHorse || e instanceof ItemEntity)) {
                entity.discard();
            }
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    level.setBlockAndUpdate(home.offset(dx, -1, dz), Blocks.AIR.defaultBlockState());
                }
            }
        }
    }

    private static Caravan check(MinecraftServer server, ServerLevel level, SettlementData data,
            TheeTest.Report report, BlockPos home) {
        final Donkey donkey = EntityType.DONKEY.create(level);
        if (donkey == null) {
            report.skip("could not create a donkey");
            return null;
        }
        donkey.moveTo(home.getX() + 0.5D, home.getY(), home.getZ() + 0.5D, 0.0F, 0.0F);
        donkey.setTamed(true);
        donkey.getSlot(400).set(new ItemStack(Items.SADDLE));
        donkey.getSlot(499).set(new ItemStack(Items.CHEST));
        donkey.getSlot(500).set(new ItemStack(Items.WHEAT, 5));
        if (!report.check("a tamed, saddled donkey with a chest is in the world",
                level.addFreshEntity(donkey) && donkey.isSaddled() && donkey.isTamed() && donkey.hasChest(),
                "saddled=" + donkey.isSaddled() + " chest=" + donkey.hasChest())) {
            return null;
        }
        final UUID id = donkey.getUUID();

        // ---- measuring ------------------------------------------------------------------
        final int room = Mounts.capacityOf(donkey);
        report.equal("its room is one stack per empty chest slot (15 slots, 1 holding wheat)",
                14 * 64, room);
        final double speed = Mounts.speedOf(donkey);
        report.check("its speed is read in blocks per second", speed > 3.0D && speed < 20.0D,
                "speed=" + speed);

        // ---- taking it -------------------------------------------------------------------
        final Mount mount = Mounts.take(donkey);
        if (!report.check("the donkey is taken into a Mount record", mount != null, "")) {
            return null;
        }
        report.check("and is no longer in the world", level.getEntity(id) == null && donkey.isRemoved(), "");
        report.equal("the record remembers where it was stabled", home, mount.home());
        report.equal("and its room and speed as measured", room, mount.capacity());

        // ---- on view ---------------------------------------------------------------------
        final List<BlockPos> road = List.of(home, home.east(5));
        final Caravan caravan = CaravanService.harnessCaravan(UUID.randomUUID(), UUID.randomUUID(),
                Map.of(Items.STONE, 1), 0L, 1000L, 0L, true, Optional.empty(), false, road, Optional.of(mount));
        data.addCaravan(caravan);
        final AbstractHorse shown = Mounts.show(level, caravan, home.getX() + 2.5D, home.getY(), home.getZ() + 0.5D,
                0.0F);
        if (!report.check("it can be shown under its caravan", shown != null, "")) {
            return caravan;
        }
        report.check("as the same horse", shown.getUUID().equals(id), "uuid=" + shown.getUUID());
        report.check("tagged as a caravan mount, AI off", shown.getTags().contains(Mounts.TAG) && shown.isNoAi(), "");
        report.equal("with its own bags", 5, shown.getSlot(500).get().getCount());
        report.check("showing it twice does not make a second one",
                Mounts.show(level, caravan, home.getX() + 2.5D, home.getY(), home.getZ() + 0.5D, 0.0F) == shown, "");

        final float wounded = shown.getMaxHealth() - 3.0F;
        shown.setHealth(wounded);
        Mounts.hide(server, caravan);
        report.check("hiding it takes it out of the world again", level.getEntity(id) == null, "");
        final float saved = caravan.mount().map(m -> m.horse().getFloat("Health")).orElse(-1.0F);
        report.check("and keeps the wound it took in view", Math.abs(saved - wounded) < 0.01F,
                "saved health=" + saved + " wounded=" + wounded);
        report.check("the record is still mounted", caravan.mounted(), "");

        // ---- dying in view -----------------------------------------------------------------
        final AbstractHorse again = Mounts.show(level, caravan, home.getX() + 2.5D, home.getY(),
                home.getZ() + 0.5D, 0.0F);
        if (report.check("it can be shown again", again != null, "")) {
            again.kill();
            report.check("killed in view, the caravan loses its horse", caravan.mount().isEmpty() && !caravan.mounted(),
                    "mount=" + caravan.mount());
            report.check("and walks on: it has not arrived yet", caravan.arrivesTick() > server.overworld().getGameTime(),
                    "arrives=" + caravan.arrivesTick());
            // The body lies there for its death animation under the same UUID. The step below
            // reuses this horse's record, and stable() rightly refuses to add a second entity
            // with a UUID already in the world, so the body goes first. In play a dead horse's
            // record is gone and is never stabled.
            again.discard();
        }

        // ---- home again ---------------------------------------------------------------------
        // The record from before it died stands in for a horse that made it back.
        Mounts.stable(server, level.dimension(), mount);
        final Entity back = level.getEntity(id);
        report.check("a returning horse is stabled where it was taken from",
                back != null && back.blockPosition().closerThan(home, 2.0D),
                back == null ? "not in the world" : "at " + back.blockPosition());
        if (back instanceof AbstractHorse horse) {
            report.check("as an ordinary horse again: untagged, AI on",
                    !horse.getTags().contains(Mounts.TAG) && !horse.isNoAi(), "");
            report.check("still tamed and saddled", horse.isTamed() && horse.isSaddled(), "");
        }
        return caravan;
    }
}
