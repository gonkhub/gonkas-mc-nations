package com.thee.the_e.broker;

// Why a Mechanical Broker did or did not trade on its last scan.
//
// Every one of these is shown to the player — on the goggle tooltip and in the
// configuration dialogue — because the failure modes here are otherwise indistinguishable
// from each other at a glance. "Nothing is happening" is the single most common thing a
// player will report about an automated block, and a Broker has eight separate perfectly
// legitimate reasons to sit still. Naming them is most of the debugging surface this block
// will ever need.
//
// Ordinals are synced to the client through a menu DataSlot, so ADD to the end of this
// list rather than reordering it — a mismatched ordinal would silently mislabel a state
// rather than fail loudly.
public enum BrokerStatus {
    // Placed but not yet scanned. Never persists past the first scan interval.
    IDLE("idle"),
    // Redstone. The deliberate off switch, checked before everything else.
    ARRESTED("arrested"),
    // No rotation reaching it, or the network is overstressed. A Broker is a machine.
    STOPPED("stopped"),
    // Numismatics is absent, so there is no currency for a trade to settle in.
    NO_CURRENCY("no_currency"),
    // Money is shelved (#11, MarketConfig.Economy): a Broker trades a colony's goods for coins,
    // and colonies hold no money for now, so every Broker stands idle until it comes back.
    MONEY_SHELVED("money_shelved"),
    // No settlement within MarketAccess range of this block.
    NO_SETTLEMENT("no_settlement"),
    // No filter set, so the Broker does not know what it deals in.
    NO_FILTER("no_filter"),
    // Sell mode, vault empty: nothing to offer.
    EMPTY("empty"),
    // Sell mode: the settlement is not short of this good. The ordinary resting state of
    // a working Broker, and NOT an error — see BrokerTradeService on deficit gating.
    NOT_NEEDED("not_needed"),
    // Sell mode: the settlement wants the goods and cannot pay for them.
    SETTLEMENT_BROKE("settlement_broke"),
    // Buy mode: already holding its target amount.
    STOCKED("stocked"),
    // Buy mode: the settlement has none of it on the shelf.
    NO_STOCK("no_stock"),
    // Buy mode: coins in the vault plus the carded account cannot cover even one unit.
    NO_FUNDS("no_funds"),
    // Buy mode: bought fewer than asked for, because that is all it could afford.
    PART_FUNDED("part_funded"),
    // The vault is full, so a purchase has nowhere to land.
    VAULT_FULL("vault_full"),
    // The settlement does not deal in this item at all (never_traded, or unpriced).
    NOT_TRADED("not_traded"),
    // Sell mode: the settlement wants the goods and has no warehouse room left for them.
    // Distinct from NOT_NEEDED, which is about demand rather than shelf space, because the
    // fix is different: a full settlement wants a tier upgrade, an unwanting one wants time.
    SETTLEMENT_FULL("settlement_full"),
    // Traded successfully on the last scan.
    TRADED("traded");

    private final String key;

    BrokerStatus(String key) {
        this.key = key;
    }

    // Translation key for the tooltip and the configuration dialogue, where there is room for
    // a sentence.
    public String translationKey() {
        return "thee.broker.status." + key;
    }

    // The same state in at most thirteen characters, for a Display Link pointed at something
    // narrow. Added after the summary source was put on a vanilla sign and rendered
    // "The settlement " -- a hard truncation of "The settlement needs none of it" that reads
    // as a sentence someone forgot to finish rather than as a status. Every value here is
    // short enough to survive a sign's fifteen columns intact; see
    // display/BrokerSummaryDisplaySource on when each form is chosen.
    public String shortTranslationKey() {
        return "thee.broker.status." + key + ".short";
    }

    // Whether this state is the block working as intended rather than something the player
    // needs to fix. Drives the colour of the status line; NOT_NEEDED and STOCKED are the
    // two that most look like faults and are not.
    public boolean healthy() {
        return this == TRADED || this == NOT_NEEDED || this == STOCKED || this == IDLE;
    }

    public static BrokerStatus byOrdinal(int ordinal) {
        BrokerStatus[] values = values();
        return ordinal < 0 || ordinal >= values.length ? IDLE : values[ordinal];
    }
}
