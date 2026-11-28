package com.thee.the_e.broker;

import net.minecraft.util.StringRepresentable;

// Which way a Mechanical Broker faces the settlement it stands in.
//
// One block, two legs, never both at once. A single Broker that both sold surplus and
// bought shortfall would be a round trip with no journey in the middle — exactly the
// arbitrage PricingEngine's roundTripMargin exists to make unprofitable, run automatically
// and forever. It would not actually print money (the spread sees to that), but it would
// churn a settlement's treasury and its trade pressure for nothing, every scan, on an
// unattended block. Two Brokers set opposite ways do the same thing at the same cost, so
// nothing is lost by making the choice explicit.
public enum BrokerMode implements StringRepresentable {
    // The Broker's stock is on the settlement's shelf: it takes what the settlement is
    // short of and is paid in spurs.
    SELL("sell"),
    // The Broker is a standing order: it keeps itself topped up to `buyTarget` of the
    // filtered good, paying the settlement for what it takes.
    BUY("buy");

    private final String name;

    BrokerMode(String name) {
        this.name = name;
    }

    public BrokerMode opposite() {
        return this == SELL ? BUY : SELL;
    }

    public static BrokerMode byOrdinal(int ordinal) {
        BrokerMode[] values = values();
        return ordinal < 0 || ordinal >= values.length ? SELL : values[ordinal];
    }

    @Override
    public String getSerializedName() {
        return name;
    }
}
