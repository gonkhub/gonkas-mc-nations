package com.thee.the_e.test;

import java.util.List;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.thee.the_e.brewing.Toasts;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.UseAnim;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

// TOASTS (thee 1.73.0, #129, brewing/Toasts). On a toast book of its own, with stand-in players:
//   - one player drinking alone gets nothing
//   - a second drinking within the window and 8 blocks gets Fellowship, and so does the first
//   - one drinking further than 8 blocks away is not in it
//   - a third close by refreshes it for all three, longer
//   - a drink after 30 seconds starts a new toast
//   - Fellowship heals and stops hunger; the line names who toasted
// The item filter is checked on its own: a tavern drink counts, a vanilla potion and a tavern
// item that is not drunk do not. The real drink (LivingEntityUseItemEvent.Finish) is not driven:
// the live hook leaves stand-in players out on purpose.
final class ToastScenario {

    private ToastScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        report.check("Fellowship is registered", BuiltInRegistries.MOB_EFFECT.containsKey(
                ResourceLocation.fromNamespaceAndPath("thee", "fellowship")));
        filter(report);

        final ServerLevel level = source.getServer().overworld();
        final ServerPlayer ann = stand(level, "theetest_ann", 0.0D, 0.0D);
        final ServerPlayer bea = stand(level, "theetest_bea", 3.0D, 2.0D);
        final ServerPlayer cal = stand(level, "theetest_cal", 20.0D, 0.0D);
        final ServerPlayer dot = stand(level, "theetest_dot", -2.0D, 4.0D);
        final ServerPlayer eve = stand(level, "theetest_eve", 1.0D, -1.0D);
        final ServerPlayer fay = stand(level, "theetest_fay", 0.0D, 1.0D);
        final List<ServerPlayer> all = List.of(ann, bea, cal, dot, eve, fay);
        all.forEach(p -> p.removeEffect(Toasts.FELLOWSHIP));
        try {
            toasts(report, ann, bea, cal, dot, eve, fay);
            effect(report, ann);
        } finally {
            all.forEach(p -> p.removeEffect(Toasts.FELLOWSHIP));
        }

        report.equal("the line names who toasted", "A toast! Ann, Bea and Cal raise their glasses.",
                Toasts.line(List.of("Ann", "Bea", "Cal")).getString());
        report.equal("two toasters: five minutes", 5 * 1200, Toasts.fellowshipTicks(2));
        report.equal("four: nine", 9 * 1200, Toasts.fellowshipTicks(4));
        report.equal("eight: twelve at most", 12 * 1200, Toasts.fellowshipTicks(8));
    }

    private static void toasts(TheeTest.Report report, ServerPlayer ann, ServerPlayer bea, ServerPlayer cal,
            ServerPlayer dot, ServerPlayer eve, ServerPlayer fay) {
        final Toasts.Book book = new Toasts.Book();
        final long t0 = 1_000L;

        final Toasts.Toast first = Toasts.drank(book, ann, t0);
        report.check("one player drinking alone gets nothing", !ann.hasEffect(Toasts.FELLOWSHIP));

        final Toasts.Toast far = Toasts.drank(book, cal, t0 + 20);
        report.check("one drinking 20 blocks off is not in the toast", far != first && !first.has(cal.getUUID()));
        report.check("and alone, gets nothing", !cal.hasEffect(Toasts.FELLOWSHIP));

        final Toasts.Toast joined = Toasts.drank(book, bea, t0 + 200);
        report.check("a second drinker close by joins the toast", joined == first && first.size() == 2,
                "size=" + first.size());
        report.equal("both get Fellowship: the second", 5 * 1200, ticks(bea));
        report.equal("and the first", 5 * 1200, ticks(ann));
        report.check("the one 20 blocks off still has none", !cal.hasEffect(Toasts.FELLOWSHIP));

        Toasts.drank(book, bea, t0 + 250);
        report.equal("drinking again is not a new toaster", 2, first.size());

        Toasts.drank(book, dot, t0 + Toasts.WINDOW_TICKS);
        report.equal("a third at the last tick of the window joins", 3, first.size());
        report.equal("and everyone's Fellowship is refreshed, longer", 7 * 1200, ticks(ann));
        report.equal("the third's too", 7 * 1200, ticks(dot));

        final Toasts.Toast later = Toasts.drank(book, eve, t0 + Toasts.WINDOW_TICKS + 1);
        report.check("a drink after 30 seconds starts a new toast", later != first && later.size() == 1);
        report.check("and on its own gives nothing", !eve.hasEffect(Toasts.FELLOWSHIP));
        Toasts.drank(book, fay, t0 + Toasts.WINDOW_TICKS + 100);
        report.check("until someone joins it", later.size() == 2 && eve.hasEffect(Toasts.FELLOWSHIP)
                && fay.hasEffect(Toasts.FELLOWSHIP), "size=" + later.size());
    }

    private static void effect(TheeTest.Report report, ServerPlayer player) {
        player.setHealth(10.0F);
        player.getFoodData().addExhaustion(3.0F);
        Toasts.FELLOWSHIP.value().applyEffectTick(player, 0);
        report.equal("Fellowship heals half a heart", 11.0F, player.getHealth());
        report.equal("and stops hunger", 0.0F, player.getFoodData().getExhaustionLevel());
        player.setHealth(player.getMaxHealth());
    }

    private static void filter(TheeTest.Report report) {
        report.check("a vanilla potion is not a tavern drink",
                !Toasts.isTavernDrink(new ItemStack(Items.POTION)));
        if (!ModList.get().isLoaded("kaleidoscope_tavern")) {
            report.check("no tavern loaded: nothing else to check here", true);
            return;
        }
        Item drink = null;
        Item notDrunk = null;
        for (Item item : BuiltInRegistries.ITEM) {
            if (!BuiltInRegistries.ITEM.getKey(item).getNamespace().equals("kaleidoscope_tavern")) {
                continue;
            }
            final boolean drunk = new ItemStack(item).getUseAnimation() == UseAnim.DRINK;
            if (drunk && drink == null) {
                drink = item;
            } else if (!drunk && notDrunk == null) {
                notDrunk = item;
            }
        }
        report.check("the tavern has a drink", drink != null);
        if (drink != null) {
            report.check("a tavern drink counts", Toasts.isTavernDrink(new ItemStack(drink)),
                    BuiltInRegistries.ITEM.getKey(drink).toString());
        }
        if (notDrunk != null) {
            report.check("a tavern item that is not drunk does not", !Toasts.isTavernDrink(new ItemStack(notDrunk)),
                    BuiltInRegistries.ITEM.getKey(notDrunk).toString());
        }
    }

    private static ServerPlayer stand(ServerLevel level, String name, double dx, double dz) {
        final ServerPlayer player = FakePlayerFactory.get(level,
                new GameProfile(UUID.nameUUIDFromBytes(name.getBytes()), name));
        player.setPos(0.5D + dx, 320.0D, 0.5D + dz);
        return player;
    }

    private static int ticks(ServerPlayer player) {
        final MobEffectInstance effect = player.getEffect(Toasts.FELLOWSHIP);
        return effect == null ? 0 : effect.getDuration();
    }
}
