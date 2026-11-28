package com.thee.the_e;

import net.neoforged.neoforge.common.ModConfigSpec;

// The mod's NeoForge config spec.
//
// Deliberately near-empty. Everything this mod is actually tuned by lives in datapack JSON
// (data/thee/market/prices.json, projects/profiles.json, village_production/profiles.json)
// so it can be edited and `/reload`ed on a running server rather than requiring a restart —
// see the design doc's Operations section. A NeoForge config would be the wrong home for any
// of it.
//
// The MDK's demo values (logDirtBlock, magicNumber, magicNumberIntroduction, items) were
// removed 2026-08-21; they existed only to print sample lines at startup. The spec itself is
// kept so `modContainer.registerConfig` has something to register and there is an obvious
// place to put a genuine config value if one is ever needed.
public class Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static final ModConfigSpec SPEC = BUILDER.build();

    private Config() {
    }
}
