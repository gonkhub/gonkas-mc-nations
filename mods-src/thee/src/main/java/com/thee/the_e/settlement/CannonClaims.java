package com.thee.the_e.settlement;

import net.neoforged.neoforge.common.NeoForge;

import rbasamoyai.createbigcannons.events.ProjectileDamageEvent;

// CLAIMED GROUND IS SHELL-PROOF (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// Create Big Cannons breaks blocks with a shell, an autocannon round or a piece of shrapnel along
// a path of its own, not through an explosion, so neither kind of claim ever saw it. Before each
// block it posts ProjectileDamageEvent on the NeoForge bus (ProjectileDamageHooks.canDamageTerrain,
// read off the 5.11.7 bytecode), and a cancelled event leaves that block standing. The event
// names no shooter, so there is nobody to let through: no shell breaks a claimed block, the
// claim's own included. The explosions at the end of a shell's flight are ordinary ones and
// were already kept off claimed blocks.
//
// Only loaded when Big Cannons is (ClaimBorders.register): this class names one of its types.
final class CannonClaims {

    private CannonClaims() {
    }

    static void register() {
        NeoForge.EVENT_BUS.addListener(CannonClaims::onShellHit);
    }

    private static void onShellHit(final ProjectileDamageEvent event) {
        if (Claims.covers(event.getLevel(), event.getPos()) && com.thee.the_e.market.MarketData.config().claims().borders()) {
            event.setCanceled(true);
        }
    }
}
