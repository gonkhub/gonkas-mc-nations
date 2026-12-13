package com.thee.the_e.test;

import com.thee.the_e.sculk.Hush;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gameevent.GameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.VanillaGameEvent;

// HUSH (thee 1.72.0, gonkhub/gonkas-mc-nations#118): a hushed zombie posts no game event and
// takes no Darkness, and the draught gives Hush. The look needs a client: an in-game check.
final class HushScenario {

    private HushScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final ServerLevel level = source.getServer().overworld();
        final BlockPos at = BlockPos.containing(level.getSharedSpawnPos().getCenter()).above(40);
        final Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            report.skip("no zombie");
            return;
        }
        zombie.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        report.check("an unhushed zombie's step is posted", !cancelled(level, zombie), "");
        final ItemStack draught = new ItemStack(Hush.DRAUGHT.get(), 2);
        final ItemStack left = draught.finishUsingItem(level, zombie);
        report.check("drinking a Hush Draught gives Hush and uses one", zombie.hasEffect(Hush.EFFECT) && left.getCount() == 1,
                "left=" + left);
        report.check("a hushed zombie's step is never posted", cancelled(level, zombie), "");
        report.check("Darkness does not take on a hushed zombie",
                !zombie.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 200)) && !zombie.hasEffect(MobEffects.DARKNESS), "");
        zombie.discard();
    }

    private static boolean cancelled(ServerLevel level, Zombie zombie) {
        return NeoForge.EVENT_BUS.post(new VanillaGameEvent(level, GameEvent.STEP, zombie.position(),
                GameEvent.Context.of(zombie))).isCanceled();
    }
}
