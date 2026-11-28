package com.thee.the_e.nation;

import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.util.StringRepresentable;

// A pending "this colony joins this nation", awaiting the other side's yes.
//
// REPLACES VassalOffer (2026-11-22). That record paired two NATIONS, which is why
// `/nation vassal invite <nation> <colony>` answered "no nation called <colony>": every
// argument in the old tree was resolved as a nation, and a colony was only ever let in by
// quietly chartering it as a nation of one first. The user's model is simpler and this record
// is that model: one side is always a nation, the other is always a colony.
//
// BOTH DIRECTIONS, one record with a `kind`, for the same reason the old one had it: the
// accept path is identical either way — the same NationService.join runs, the same road check
// applies — and the only difference is which side is entitled to say yes.
//
//   INVITE   the nation asked. The COLONY's owner accepts.
//   REQUEST  the colony asked. The NATION's founder accepts.
//
// Stored and answered rather than applied at once, because membership is by agreement only
// (NATIONS.md, "Absentees, reconsidered"). There is no route into a nation that bypasses the
// colony's owner, and none that bypasses the nation's founder either.
//
// Keyed on the (nation, colony) PAIR: one live invite per pair, whichever direction it runs.
// A nation re-inviting replaces its own invite, and a colony requesting to join a nation that
// has already invited it is simply an acceptance — the command layer handles that case.
public record MembershipInvite(UUID nation, UUID colony, Kind kind, long madeTick) {
    public static final Codec<MembershipInvite> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("nation").forGetter(MembershipInvite::nation),
            UUIDUtil.CODEC.fieldOf("colony").forGetter(MembershipInvite::colony),
            Kind.CODEC.fieldOf("kind").forGetter(MembershipInvite::kind),
            Codec.LONG.optionalFieldOf("madeTick", 0L).forGetter(MembershipInvite::madeTick)
    ).apply(instance, MembershipInvite::new));

    public enum Kind implements StringRepresentable {
        INVITE("invite"),
        REQUEST("request");

        public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);

        private final String name;

        Kind(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    // Whether the COLONY side is the one that answers. Derived from `kind` rather than stored,
    // so it can never disagree with it.
    public boolean colonyAnswers() {
        return kind == Kind.INVITE;
    }

    public boolean involves(UUID nationOrColony) {
        return nation.equals(nationOrColony) || colony.equals(nationOrColony);
    }
}
