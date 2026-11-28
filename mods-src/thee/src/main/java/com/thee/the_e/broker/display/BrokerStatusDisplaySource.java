package com.thee.the_e.broker.display;

import com.simibubi.create.content.redstone.displayLink.DisplayLinkContext;
import com.simibubi.create.content.redstone.displayLink.source.SingleLineDisplaySource;
import com.simibubi.create.content.redstone.displayLink.target.DisplayTargetStats;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

// What a Mechanical Broker did, or did not do, on its last scan.
//
// This is the source that earns the feature. A Broker has eight separate perfectly legitimate
// reasons to sit still (see BrokerStatus), and the single most common thing a player will
// report about an automated block is that nothing is happening. Putting the reason on a sign
// above the machine answers that without anyone opening anything.
//
// Shows the status NAME, never the detail line. The detail ("HallA took 30 rail for 307
// spurs") is the better read where there is room for it, and it goes on the summary source;
// here it would be truncated to nonsense on the signs and nixie tubes this one exists for,
// and a truncated explanation is worse than a terse one. The name itself comes in two lengths
// and the target's real column budget picks between them. Both sources read the same synced
// fields, so they cannot disagree about what the block is doing.
public class BrokerStatusDisplaySource extends SingleLineDisplaySource {
    @Override
    protected MutableComponent provideLine(DisplayLinkContext context, DisplayTargetStats stats) {
        MechanicalBrokerBlockEntity broker = BrokerDisplaySources.brokerOf(context);
        if (broker == null) {
            return Component.empty();
        }
        // The short form only when the full one will not fit, so a display board reads
        // "The settlement needs none of it" and a sign reads "Not needed" -- rather than the
        // sign reading "The settlement " and looking like a bug.
        MutableComponent full = Component.translatable(broker.status().translationKey());
        return full.getString().length() <= Math.max(1, stats.maxColumns())
                ? full
                : Component.translatable(broker.status().shortTranslationKey());
    }

    @Override
    protected boolean allowsLabeling(DisplayLinkContext context) {
        return true;
    }
}
