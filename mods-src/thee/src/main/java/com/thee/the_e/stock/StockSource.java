package com.thee.the_e.stock;

import net.minecraft.world.item.Item;

// Where tradeable goods live.
//
// Two implementations: a Settlement's own ledger, and a colony's caravan-station ledger.
// BOTH are global SavedData, which is the whole reason this interface is as small as it is.
//
// It briefly carried an `availability()` state — LIVE / UNLOADED / ABSENT — back when stock
// was going to be read straight out of a Minecolonies warehouse. A warehouse is block
// entities, so it can simply be unreachable, and callers had to be able to tell "holds none"
// from "could not look".
//
// The caravan station removed that problem rather than solving it: its ledger is global data
// keyed by colony, so it answers with no chunks loaded, and `thee` never touches the
// warehouse at all. Goods reach a station through Minecolonies' own request and courier
// system, which means the loaded/unloaded distinction belongs to Minecolonies and not to us.
// The state went with it — an enum whose only value is LIVE is a lie waiting to be told.
public interface StockSource {

    int count(Item item);

    // Removes up to `amount`, returns how many were actually taken.
    int withdraw(Item item, int amount);

    // Adds up to `amount`, returns how many were actually accepted — a ledger can be capped.
    int deposit(Item item, int amount);

    // How much more this store will take, in items, across all types.
    //
    // ADDED when CaravanService was re-pointed off Settlement, which is a change to the
    // "trimmed to four methods" note above and worth justifying rather than quietly making.
    // The caravan layer uses it in three places to decide how much to ORDER, before any
    // deposit is attempted (CaravanService.orderable, resaleDemand, doorstepLoadCap).
    // deposit() cannot answer that: by the time it tells you it accepted less than asked,
    // the goods have already been withdrawn from the other end and the caravan is committed.
    // A caller that can only discover a cap by hitting it has to be able to un-ship, and
    // un-shipping is exactly the kind of compensating write that duplicates goods.
    int remainingCapacity();

    // Everything held, as item -> count. Read-only.
    //
    // ADDED for the same re-point, and for one caller that genuinely cannot be served by
    // count(): CaravanService.gatherProvisions draws a caravan's rations from whatever food
    // the origin happens to hold, because provisions are a fungible pool rather than one
    // named item. "Which foods do you have" is not a question count(item) can answer, and
    // the alternative — asking count() for every item in the registry — is a few thousand
    // map lookups per staging check to find a handful of entries.
    java.util.Map<Item, Integer> contents();

    // For log lines. A caravan failure that cannot say which end it failed at is not worth
    // logging.
    String describe();
}
