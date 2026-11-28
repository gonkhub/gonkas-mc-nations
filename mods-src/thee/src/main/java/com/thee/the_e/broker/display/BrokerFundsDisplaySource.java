package com.thee.the_e.broker.display;

import com.simibubi.create.content.redstone.displayLink.DisplayLinkContext;
import com.simibubi.create.content.redstone.displayLink.source.NumericSingleLineDisplaySource;
import com.simibubi.create.content.redstone.displayLink.target.DisplayTargetStats;

import com.thee.the_e.broker.MechanicalBrokerBlockEntity;

import net.minecraft.network.chat.MutableComponent;

// Every spur a Mechanical Broker can actually reach, in spurs.
//
// COINS IN THE TILL PLUS THE CARDED ACCOUNT, deliberately as one number rather than two.
// The question this source exists to answer is "will my buy-mode Broker keep buying", and the
// money path does not care which side of the card the spurs are on — MarketTransaction.buy
// spends the till first and charges the account for the shortfall, so what bounds the next
// purchase is the sum. Splitting it would put a figure on a sign that no single decision is
// ever made from.
//
// A Broker with no card contributes nothing from the card half: cardFunds() answers -1 for
// "no card", which is a sentinel and not a balance, so it is floored at zero here rather than
// quietly subtracting a spur from the till.
public class BrokerFundsDisplaySource extends NumericSingleLineDisplaySource {
    @Override
    protected MutableComponent provideLine(DisplayLinkContext context, DisplayTargetStats stats) {
        MechanicalBrokerBlockEntity broker = BrokerDisplaySources.brokerOf(context);
        if (broker == null) {
            return ZERO.copy();
        }
        return BrokerDisplaySources.number(broker.coins() + Math.max(0L, broker.cardFunds()));
    }

    @Override
    protected boolean allowsLabeling(DisplayLinkContext context) {
        return true;
    }
}
