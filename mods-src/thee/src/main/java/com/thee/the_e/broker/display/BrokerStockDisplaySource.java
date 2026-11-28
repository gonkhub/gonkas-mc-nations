package com.thee.the_e.broker.display;

import com.simibubi.create.content.redstone.displayLink.DisplayLinkContext;
import com.simibubi.create.content.redstone.displayLink.source.NumericSingleLineDisplaySource;
import com.simibubi.create.content.redstone.displayLink.target.DisplayTargetStats;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;

import net.minecraft.network.chat.MutableComponent;

// How many units of its good a Mechanical Broker is holding.
//
// Numeric rather than plain single-line, which is not cosmetic: NumericSingleLineDisplaySource
// is what teaches a flap display to roll the value as digits instead of as scrolling letters,
// and it is the difference between a Broker bank reading like a departure board and reading
// like a wall of text.
//
// Reports the COUNT ONLY, not "1,240 / 2,048". A bare number is what a nixie tube, a
// comparator-minded player and a flap display all want, and the ceiling is a constant the
// player already chose — it does not need repeating on every refresh. The summary source
// carries the fraction for the one place there is room for it.
public class BrokerStockDisplaySource extends NumericSingleLineDisplaySource {
    @Override
    protected MutableComponent provideLine(DisplayLinkContext context, DisplayTargetStats stats) {
        MechanicalBrokerBlockEntity broker = BrokerDisplaySources.brokerOf(context);
        return broker == null ? ZERO.copy() : BrokerDisplaySources.number(broker.storedCount());
    }

    @Override
    protected boolean allowsLabeling(DisplayLinkContext context) {
        return true;
    }
}
