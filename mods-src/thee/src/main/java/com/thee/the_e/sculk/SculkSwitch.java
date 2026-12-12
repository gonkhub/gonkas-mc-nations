package com.thee.the_e.sculk;

import com.thee.the_e.market.MarketData;

// Is the Sculk running? (#80.) Off by default: the whole system is shelved until it gets its
// own update. Every hook in SculkEvents, the catalyst sweep, the claim gate and the map layer
// ask here, so `grep SculkSwitch.` lists exactly what comes back when `sculk.enabled` is true.
// Nothing is deleted while it is off: nodes keep their mass and their Hearts.
public final class SculkSwitch {

    private SculkSwitch() {
    }

    // TEST ONLY, the Economy.withEconomy arrangement: the harness forces the answer for one
    // scenario so the Sculk scenarios stay covered while shipped config has it off.
    private static Boolean testOverride;

    public static boolean enabled() {
        final Boolean forced = testOverride;
        return forced != null ? forced : MarketData.config().sculk().enabled();
    }

    // Does beating the Sculk back pay spurs (`sculk.bounty`, off since 1.69.0, #118)? A scenario
    // that forces the Sculk forces this the same way, so the scenarios written while the bounty
    // was the point of it keep testing the money path they were written to test.
    public static boolean bounty() {
        final Boolean forced = testOverride;
        return forced != null ? forced : MarketData.config().sculk().bounty();
    }

    public static void with(boolean enabled, Runnable body) {
        final Boolean previous = testOverride;
        testOverride = enabled;
        try {
            body.run();
        } finally {
            testOverride = previous;
        }
    }
}
