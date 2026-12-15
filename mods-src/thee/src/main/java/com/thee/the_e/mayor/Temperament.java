package com.thee.the_e.mayor;

import java.util.UUID;

import org.jetbrains.annotations.Nullable;

// A SELF-RUNNING COLONY'S TEMPERAMENT (#134). Every colony the puppet mayor runs builds toward the
// same finished town (docs/PUPPET-MAYOR.md 3.3), but not all in the same order: after the shared
// basics a builder raises its builders and town hall first, a trader its gatehouse, couriers and
// warehouse, a fisher its docks, a farmer its fields, a scholar its university. It also changes
// what the colony's station is keenest to sell (StationService).
//
// Rolled ONCE per colony from its settlement id, so it is the same on every server start, and then
// kept in MayorState so it never changes even if this roll ever does. A colony nobody owns keeps its
// roll; the owner of a colony may choose instead, on the Mayor page or with /mayor temperament
// (the user's ruling, 2026-12-15: "if a player manually changes one of their colonies to be run by
// a puppet mayor, allow them to choose which temperament to prioritize"). Plain Java: no Minecraft.
public enum Temperament {
    BUILDER("builder", "Builder", "keen to build"),
    TRADER("trader", "Trader", "keen to sell"),
    FISHER("fisher", "Fisher", "keen on the water"),
    FARMER("farmer", "Farmer", "keen on its fields"),
    SCHOLAR("scholar", "Scholar", "keen to learn");

    private final String id;
    private final String title;
    private final String blurb;

    Temperament(String id, String title, String blurb) {
        this.id = id;
        this.title = title;
        this.blurb = blurb;
    }

    // What is saved.
    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    // The Mayor page's line: "Trader - keen to sell."
    public String describe() {
        return title + " \u2014 " + blurb + ".";
    }

    @Nullable
    public static Temperament byId(@Nullable String id) {
        for (Temperament each : values()) {
            if (each.id.equals(id)) {
                return each;
            }
        }
        return null;
    }

    // The one after this, round to the first again: what the Mayor page's button moves to.
    public Temperament next() {
        return values()[(ordinal() + 1) % values().length];
    }

    // The roll: a fixed mix of the settlement id, so one colony always gets the same one and many
    // colonies spread over all five.
    public static Temperament roll(UUID id) {
        long mixed = id.getMostSignificantBits() ^ Long.rotateLeft(id.getLeastSignificantBits(), 29);
        mixed = (mixed ^ (mixed >>> 30)) * 0xBF58476D1CE4E5B9L;
        mixed = (mixed ^ (mixed >>> 27)) * 0x94D049BB133111EBL;
        mixed ^= mixed >>> 31;
        return values()[(int) Math.floorMod(mixed, (long) values().length)];
    }
}
