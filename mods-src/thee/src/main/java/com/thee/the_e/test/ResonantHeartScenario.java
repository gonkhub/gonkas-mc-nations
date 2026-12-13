package com.thee.the_e.test;

import com.thee.the_e.sculk.ResonantHeart;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;

// THE RESONANT HEART (thee 1.72.0, #118), on a zombie: the rig has no player, and the upgrade is
// written against any living thing. Costs 1, 2, 4, 8, 16; +1 heart each; five at most; and the
// health comes back from what was taken, which is what login and respawn do.
final class ResonantHeartScenario {

    private ResonantHeartScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final ServerLevel level = source.getServer().overworld();
        final Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            report.skip("no zombie");
            return;
        }
        final double base = zombie.getMaxHealth();
        final ItemStack hearts = new ItemStack(ResonantHeart.ITEM.get(), 64);
        hearts.setCount(31);
        for (int i = 0; i < ResonantHeart.MAX; i++) {
            ResonantHeart.take(zombie, hearts);
        }
        report.equal("five steps taken", ResonantHeart.MAX, ResonantHeart.taken(zombie));
        report.equal("costing 1+2+4+8+16 = 31", 0, hearts.getCount());
        report.check("for five more hearts", zombie.getMaxHealth() == base + 10.0D, "max=" + zombie.getMaxHealth());
        hearts.setCount(64);
        ResonantHeart.take(zombie, hearts);
        report.check("and no sixth", ResonantHeart.taken(zombie) == ResonantHeart.MAX && hearts.getCount() == 64, "");

        final Zombie fresh = EntityType.ZOMBIE.create(level);
        final ItemStack one = new ItemStack(ResonantHeart.ITEM.get(), 1);
        ResonantHeart.take(fresh, one);
        final ItemStack shortOf = new ItemStack(ResonantHeart.ITEM.get(), 1);
        ResonantHeart.take(fresh, shortOf);
        report.check("the second step needs two at once", ResonantHeart.taken(fresh) == 1 && shortOf.getCount() == 1, "");
        fresh.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .removeModifier(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("thee", "resonant_heart"));
        ResonantHeart.refresh(fresh);
        report.check("health is put back from what was taken", fresh.getMaxHealth() == base + 2.0D, "max=" + fresh.getMaxHealth());
        zombie.discard();
        fresh.discard();
    }
}
