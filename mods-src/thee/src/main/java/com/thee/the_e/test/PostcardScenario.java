package com.thee.the_e.test;

import java.util.UUID;

import com.thee.the_e.proto.Prototypes;
import com.thee.the_e.proto.postcard.PostcardData;
import com.thee.the_e.proto.postcard.Postcards;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

// PROTOTYPE - POSTCARDS (gonkhub/gonkas-mc-nations#140), on a record of its own; no player needed:
//   - a written card is paper that knows it is a card, says what was written and how far out
//   - the post's travel time grows with distance and stays between its floor and ceiling
//   - a card in the post is only collected by its recipient, only once due, and survives a save
//   - the switch in data/thee/prototypes/postcards.json is read
final class PostcardScenario {

    private PostcardScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        report.check("the shipped prototype file switches postcards on", Prototypes.on(Postcards.NAME));

        final UUID alice = TestFixtures.ALICE;
        final ItemStack card = Postcards.write("Alice", alice, "Wish you were here. The dunes go on forever and "
                + "the sand gets in everything", Component.literal("Desert"), 30000, 40000, true, 12L);
        report.check("a written card is a postcard", Postcards.isCard(card));
        report.check("and not yet posted", !Postcards.posted(card));
        report.check("plain paper is not a postcard", !Postcards.isCard(new ItemStack(net.minecraft.world.item.Items.PAPER)));
        final String lore = String.join("|", card.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream()
                .map(Component::getString).toList());
        report.check("the card carries the message, wrapped", lore.startsWith("Wish you were here."), lore);
        report.check("and says how far out it was written", lore.contains("50,000 blocks out"), lore);

        final long min = Postcards.travel(0);
        final long far = Postcards.travel(1_000_000);
        report.equal("a card next door takes the floor, a minute", 1200L, min);
        report.equal("a card across the world takes the ceiling, two days", 48_000L, far);
        report.equal("8,000 blocks is one day", 24_000L, Postcards.travel(8000));
        report.equal("a card goes as far as the farther end is from the middle", 5000,
                Postcards.distance(new PostcardData.Seen(0, 0, true, "A"), new PostcardData.Seen(3000, 4000, true, "B")));
        report.equal("and not the line between: opposite sides of the world are no farther apart", 5000,
                Postcards.distance(new PostcardData.Seen(-3000, -4000, true, "A"), new PostcardData.Seen(3000, 4000, true, "B")));

        final PostcardData post = new PostcardData();
        final UUID bob = TestFixtures.BOB;
        post.post(new PostcardData.Pending(bob, "Bob", "Alice", card, 100L, 5000));
        report.check("nothing for Alice", post.collect(alice, 1000L).isEmpty());
        report.check("nothing for Bob before it is due", post.collect(bob, 99L).isEmpty());
        final PostcardData loaded = PostcardData.load(post.save(new CompoundTag(), server.registryAccess()),
                server.registryAccess());
        report.equal("the post survives a save", 1, loaded.all().size());
        report.check("with its card", loaded.all().size() == 1 && Postcards.isCard(loaded.all().get(0).card()));
        report.equal("Bob collects it once it is due", 1, loaded.collect(bob, 100L).size());
        report.check("and only once", loaded.collect(bob, 200L).isEmpty());

        post.seen(bob, new PostcardData.Seen(10, 10, true, "Bob"));
        report.equal("a player the post has seen is found by name, any case", bob, post.named("bOB"));
        report.check("a name the post never saw is nobody", post.named("Notch") == null);

        final PostcardData box = new PostcardData();
        box.post(new PostcardData.Pending(bob, "Bob", "Alice", Postcards.write("Alice", alice, "hi",
                Component.literal("Plains"), 0, 0, true, 1L), 100L, 5000));
        report.check("a card is kept while it may still be collected", box.expired(1000L, 5000L).isEmpty());
        final var stale = box.expired(5100L, 5000L);
        report.equal("and taken out once it has waited too long", 1, stale.size());
        final PostcardData.Pending back = stale.isEmpty() ? null : Postcards.returned(stale.get(0), 5100L);
        report.check("it goes back to its writer", back != null && back.to().equals(alice) && back.due() == 5100L);
        report.check("once: a returned card nobody collects is gone",
                back != null && Postcards.returned(back, 99_999L) == null);

        final boolean was = Prototypes.force(Postcards.NAME, false);
        report.check("the switch turns it off", !Prototypes.on(Postcards.NAME));
        Prototypes.force(Postcards.NAME, was);
    }
}
