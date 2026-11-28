package com.thee.the_e.nation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

// Every operation that changes nation shape, and every derived view of it.
//
// Nation itself is deliberately dumb: it holds fields and marks its parent dirty. Anything
// that has to reason about more than one nation at a time lives here, because the
// invariant that matters is cross-nation: "this colony already belongs to someone" is not
// visible from inside one Nation.
//
// The registry is passed in rather than looked up. Nations live in SettlementData (see
// Nation's header), and taking the collection as a parameter keeps this class free of any
// dependency on the settlement package, so the package graph stays one-way.
public final class NationService {

    private NationService() {
    }

    // ---- registry views -------------------------------------------------------------

    @Nullable
    public static Nation holding(Iterable<Nation> nations, UUID settlementId) {
        for (Nation nation : nations) {
            if (nation.holds(settlementId)) {
                return nation;
            }
        }
        return null;
    }

    @Nullable
    public static Nation byName(Iterable<Nation> nations, String name) {
        for (Nation nation : nations) {
            if (nation.name().equalsIgnoreCase(name)) {
                return nation;
            }
        }
        return null;
    }

    @Nullable
    public static Nation byId(Iterable<Nation> nations, UUID id) {
        for (Nation nation : nations) {
            if (nation.id().equals(id)) {
                return nation;
            }
        }
        return null;
    }

    // Are these two settlements in the SAME nation?
    //
    // Used by the caravan layer to waive the bridge toll on a route that passes through the
    // buyer's own nation — a nation taxing its own colonies for passage is the thing that
    // makes no sense. See CaravanService's relay paths.
    //
    // This used to be `sameEmpire`, a walk over overlord links. With one level of membership
    // it is a single lookup: there is no graph left to walk.
    //
    // False when either settlement is held by no nation at all, which is the common case and
    // the right answer: an unaligned colony charges and is charged like anyone else.
    public static boolean sameNation(Iterable<Nation> nations, UUID settlementA, UUID settlementB) {
        if (settlementA.equals(settlementB)) {
            return true;
        }
        final Nation holder = holding(nations, settlementA);
        return holder != null && holder.holds(settlementB);
    }

    // ---- membership -----------------------------------------------------------------

    public enum Result {
        OK,
        // The colony is already in a nation. If it is that nation's SEAT, the nation has to be
        // dissolved first; otherwise the colony leaves first. Both are deliberate — see Nation.
        ALREADY_MEMBER,
        IS_SEAT,
        NOT_A_MEMBER
    }

    // The only path that adds a colony to a nation after founding. Called once both sides have
    // agreed (an accepted MembershipInvite); the consent and the road check live in the
    // command layer, because they need players and loaded colonies and this class needs
    // neither.
    public static Result join(Iterable<Nation> nations, Nation nation, UUID settlementId) {
        final Nation holder = holding(nations, settlementId);
        if (holder != null) {
            return holder.seat().equals(settlementId) ? Result.IS_SEAT : Result.ALREADY_MEMBER;
        }
        nation.addMember(settlementId);
        return Result.OK;
    }

    // A colony leaving its nation. Unconditional for the same reason secession was: NATIONS.md
    // guarantees the right to leave "at any time, at no cost beyond losing the benefits", and
    // anything that could trap a small player inside somebody else's nation would undo the
    // reason membership is opt-in. The one refusal is the seat, which dissolves instead.
    public static Result leave(Nation nation, UUID settlementId) {
        if (nation.seat().equals(settlementId)) {
            return Result.IS_SEAT;
        }
        return nation.removeMember(settlementId) ? Result.OK : Result.NOT_A_MEMBER;
    }

    // ---- treasury -------------------------------------------------------------------


    // ---- founding -------------------------------------------------------------------

    // Colours are assigned by spreading hues around the wheel rather than randomly, so two
    // nations founded minutes apart are visually distinct on the map instead of being two
    // similar browns. MAP.md needs a colour per nation and the player sees a bad one
    // immediately.
    // The step is the golden ratio conjugate, which is the standard trick for sequential
    // hues that never bunch up however many you ask for.
    //
    // Conversion written out rather than calling java.awt.Color.HSBtoRGB: it is six lines
    // of arithmetic, and dragging java.awt onto a dedicated server for six lines is the
    // kind of dependency that works right up until it meets a headless JVM.
    public static int colourFor(int existingNationCount) {
        float hue = (existingNationCount * 0.618033988749895f) % 1.0f;
        return hsvToRgb(hue, 0.65f, 0.85f);
    }

    private static int hsvToRgb(float h, float s, float v) {
        int sector = (int) (h * 6.0f) % 6;
        float f = h * 6.0f - (float) Math.floor(h * 6.0f);
        float p = v * (1.0f - s);
        float q = v * (1.0f - f * s);
        float t = v * (1.0f - (1.0f - f) * s);
        float r;
        float g;
        float b;
        switch (sector) {
            case 0 -> { r = v; g = t; b = p; }
            case 1 -> { r = q; g = v; b = p; }
            case 2 -> { r = p; g = v; b = t; }
            case 3 -> { r = p; g = q; b = v; }
            case 4 -> { r = t; g = p; b = v; }
            default -> { r = v; g = p; b = q; }
        }
        return (channel(r) << 16) | (channel(g) << 8) | channel(b);
    }

    private static int channel(float value) {
        return Math.clamp((int) (value * 255.0f + 0.5f), 0, 255);
    }

    public static Nation found(UUID id, String name, UUID seatSettlement, @Nullable UUID founder,
            long tick, int colour) {
        return new Nation(id, name, seatSettlement, Optional.ofNullable(founder),
                List.of(seatSettlement), 0L, colour, tick, List.of(), "");
    }
}
