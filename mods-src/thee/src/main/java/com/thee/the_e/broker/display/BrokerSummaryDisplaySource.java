package com.thee.the_e.broker.display;

import java.util.ArrayList;
import java.util.List;

import com.simibubi.create.api.behaviour.display.DisplaySource;
import com.simibubi.create.content.redstone.displayLink.DisplayLinkContext;
import com.simibubi.create.content.redstone.displayLink.target.DisplayTargetStats;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// The whole Broker on one display: what it deals in, how full it is, whether it is working,
// what it has to spend, and which settlement it is talking to.
//
// ORDERED BY WHAT GETS CUT. A Display Link hands every source a row budget, and it is small:
// a sign is four lines. So the list below is not "everything about the block", it is
// "everything, ranked, so that truncating it still leaves the useful part". Identity first
// (a rack of Brokers is a wall of identical brass boxes), then fill, then whether it is
// working at all, then money, and the settlement name last — that one is usually obvious from
// where the player is standing, which is exactly what makes it the line to lose.
//
// The status row degrades in three steps against the target's real column budget -- detail,
// full name, short name -- rather than being truncated. See status() below. That is the one
// place in this feature where a wide display genuinely earns more than a narrow one, and
// measuring it rather than guessing is what stops a sign reading "The settlement " where a
// display board reads "The settlement needs none of it".
public class BrokerSummaryDisplaySource extends DisplaySource {
    @Override
    public List<MutableComponent> provideText(DisplayLinkContext context, DisplayTargetStats stats) {
        MechanicalBrokerBlockEntity broker = BrokerDisplaySources.brokerOf(context);
        if (broker == null) {
            return EMPTY;
        }

        int columns = Math.max(1, stats.maxColumns());
        List<MutableComponent> lines = new ArrayList<>();

        Item good = broker.filteredItem() != Items.AIR ? broker.filteredItem() : broker.storedGood();
        Component goodName = good == Items.AIR
                ? Component.translatable("thee.broker.no_filter")
                : new ItemStack(good).getHoverName();
        lines.add(clip(Component.translatable("thee.broker.display.headline",
                Component.translatable("thee.broker.mode." + broker.mode().getSerializedName()),
                goodName), columns));

        lines.add(clip(Component.literal(
                BrokerDisplaySources.number(broker.storedCount()).getString()
                        + " / " + BrokerDisplaySources.number(broker.capacity()).getString()), columns));

        lines.add(clip(status(broker, columns), columns));

        lines.add(clip(Component.translatable("thee.broker.display.funds",
                BrokerDisplaySources.number(broker.coins() + Math.max(0L, broker.cardFunds()))), columns));

        lines.add(clip(broker.servingName().isEmpty()
                ? Component.translatable("thee.broker.serving_none")
                : Component.literal(broker.servingName()), columns));

        // The Link itself also truncates, but doing it here means the ROWS THAT SURVIVE are
        // the ones chosen above rather than whichever ones happened to be first in a list
        // written for a display board.
        int rows = Math.max(1, stats.maxRows());
        return lines.size() <= rows ? lines : new ArrayList<>(lines.subList(0, rows));
    }

    // The most informative form of the status that actually fits, in three steps: the detail
    // line ("HallA took 30 rail for 307 spurs"), then the full status name, then the short
    // one. Each step is only taken because the one before it did not fit, so a display board
    // gets the sentence and a sign gets "Not needed" -- rather than both getting the same
    // sentence with one of them showing the first fifteen characters of it.
    private static MutableComponent status(MechanicalBrokerBlockEntity broker, int columns) {
        if (!broker.statusDetail().isEmpty() && broker.statusDetail().length() <= columns) {
            return Component.literal(broker.statusDetail());
        }
        MutableComponent full = Component.translatable(broker.status().translationKey());
        return full.getString().length() <= columns
                ? full
                : Component.translatable(broker.status().shortTranslationKey());
    }

    // Truncated rather than wrapped: each row above is one fact, and a fact spilling onto the
    // next row would silently push the row below it off the bottom of a four-line sign.
    private static MutableComponent clip(Component line, int columns) {
        String text = line.getString();
        return text.length() <= columns
                ? Component.literal(text)
                : Component.literal(text.substring(0, columns));
    }
}
