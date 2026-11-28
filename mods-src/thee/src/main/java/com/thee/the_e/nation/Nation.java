package com.thee.the_e.nation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.world.level.saveddata.SavedData;

// One sovereign nation (NATIONS.md).
//
// A nation owns settlements; a settlement never owns a nation. Membership lives here and
// nowhere else, so a settlement needs no nation field and cannot disagree with one — the
// dangling-reference class of bug that two-sided links always eventually produce. The cost
// is that "which nation holds this settlement" is a scan; at the cardinality this pack
// expects (a handful of nations, a few dozen colonies) that is the same trade SettlementData
// already makes for settlements themselves.
//
// ONE LEVEL, AND ONLY ONE (2026-11-22, the membership rework). A nation holds COLONIES. It
// does not hold other nations, and there is no overlord link, no empire graph and no
// "vassal". That layer was built first — nations agreeing to answer to other nations — and
// it had the shape backwards for how the user wants the map to read: a player founds a
// nation, then INVITES COLONIES into it, and each colony that accepts becomes part of the
// nation's territory while keeping its own Minecolonies borders, name and owner. See
// MembershipInvite for the consent half and NationService.join for the write.
//
// What the old vassal layer bought is kept, re-keyed onto plain membership: research and
// soldiers are leased from your own nation, caravans pay no bridge toll inside it, and the
// nation's leadership gets build rights in member colonies (SeatRights).
//
// A colony that is already some nation's SEAT cannot join another nation: it dissolves its
// own first. That is the whole of the "nation inside a nation" question, answered by not
// having one.
//
// Mutations mark the owning SavedData dirty through the parent link, the same pattern
// Settlement uses, so callers can hold a Nation reference and mutate it directly.
//
// Nations are stored IN SettlementData, not in a SavedData of their own: a lease moves spurs
// out of a settlement's ledger and into a nation's, so the two must be written in one file or
// a crash between two saves could duplicate or destroy money. The parent link is typed as
// vanilla SavedData rather than SettlementData purely to keep the package dependency
// one-way — settlement imports nation for the codec, and nation imports nothing of
// settlement's.
public class Nation {
    // Mid grey. Only ever seen if a nation is created without a colour, which the service
    // does not do — nations get a colour at founding because the map needs one (MAP.md) and
    // a nation that renders identically to its neighbour is a bug the player sees first.
    //
    // Declared above CODEC and not below it: a static initialiser cannot forward-reference a
    // constant declared later in the same class, which javac rejects outright.
    public static final int DEFAULT_COLOUR = 0x9E9E9E;

    public static final Codec<Nation> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Nation::id),
            Codec.STRING.fieldOf("name").forGetter(Nation::name),
            UUIDUtil.CODEC.fieldOf("seat").forGetter(Nation::seat),
            UUIDUtil.CODEC.optionalFieldOf("founder").forGetter(Nation::founder),
            UUIDUtil.CODEC.listOf().optionalFieldOf("members", List.<UUID>of()).forGetter(Nation::memberList),
            Codec.LONG.optionalFieldOf("treasury", 0L).forGetter(Nation::treasury),
            Codec.INT.optionalFieldOf("colour", DEFAULT_COLOUR).forGetter(Nation::colour),
            Codec.LONG.optionalFieldOf("foundedTick", 0L).forGetter(Nation::foundedTick),
            // The hand-drawn territory outline: x0,z0,x1,z1,... in block coordinates of
            // `territoryDim`. Empty means "never drawn", and the map falls back to a shape
            // generated around the member colonies (TerritoryService.autoOutline).
            Codec.INT.listOf().optionalFieldOf("territory", List.<Integer>of())
                    .forGetter(Nation::territoryList),
            Codec.STRING.optionalFieldOf("territoryDim", "").forGetter(Nation::territoryDim)
    ).apply(instance, Nation::new));

    private final UUID id;
    private String name;
    // The capital. Always also present in `members` — the invariant is maintained by
    // NationService rather than enforced here, because a Nation loaded from an older save
    // should not refuse to deserialize over it.
    private UUID seat;
    @Nullable
    private final UUID founder;
    // LinkedHashSet, not List: membership is a set (adding twice is meaningless) but the
    // map draws territory in iteration order, so a stable order keeps the rendering from
    // flickering between saves.
    private final LinkedHashSet<UUID> members = new LinkedHashSet<>();
    private long treasury;
    private int colour;
    private final long foundedTick;
    // See the codec. A flat int array rather than a list of points because it is copied
    // straight into a network payload and the client draws from it every frame.
    private int[] territory;
    private String territoryDim;

    @Nullable
    private SavedData parent;

    // NO overlord PARAMETER. Saves written before the membership rework carry an "overlord"
    // key; RecordCodecBuilder ignores fields it does not declare, so those links are dropped
    // on load and every former vassal nation simply comes back independent. That is the
    // deliberate migration: nothing is merged into anything without its owner agreeing.
    Nation(UUID id, String name, UUID seat, Optional<UUID> founder, List<UUID> members,
            long treasury, int colour, long foundedTick, List<Integer> territory,
            String territoryDim) {
        this.id = id;
        this.name = name;
        this.seat = seat;
        this.founder = founder.orElse(null);
        this.members.addAll(members);
        this.treasury = treasury;
        this.colour = colour;
        this.foundedTick = foundedTick;
        this.territory = territory.stream().mapToInt(Integer::intValue).toArray();
        this.territoryDim = territoryDim;
    }

    public void attach(SavedData parent) {
        this.parent = parent;
    }

    private void dirty() {
        if (parent != null) {
            parent.setDirty();
        }
    }

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
        dirty();
    }

    public UUID seat() {
        return seat;
    }

    public void setSeat(UUID settlementId) {
        this.seat = settlementId;
        this.members.add(settlementId);
        dirty();
    }

    public Optional<UUID> founder() {
        return Optional.ofNullable(founder);
    }

    public Set<UUID> members() {
        return java.util.Collections.unmodifiableSet(members);
    }

    // Codec getter. Separate from members() so the public accessor can stay an unmodifiable
    // Set while the codec gets the List it wants.
    private List<UUID> memberList() {
        return new ArrayList<>(members);
    }

    public boolean holds(UUID settlementId) {
        return members.contains(settlementId);
    }

    public int size() {
        return members.size();
    }

    public boolean addMember(UUID settlementId) {
        boolean added = members.add(settlementId);
        if (added) {
            dirty();
        }
        return added;
    }

    // Returns false when the settlement is the seat: a nation cannot release its own
    // capital and remain coherent. A seat that wants out dissolves the nation instead. Moving the seat first is the caller's job, and making
    // that explicit here is better than silently leaving a nation whose seat is not a
    // member.
    public boolean removeMember(UUID settlementId) {
        if (settlementId.equals(seat)) {
            return false;
        }
        boolean removed = members.remove(settlementId);
        if (removed) {
            dirty();
        }
        return removed;
    }

    public long treasury() {
        return treasury;
    }

    // Returns false rather than throwing or clamping when the balance is short. Callers in
    // this pack are mostly economic (tithes, buying back a lost tier) and all of them need
    // to know whether the spend happened; a silent clamp would let an empire fund something
    // it could not pay for.
    public boolean withdraw(long spurs) {
        if (spurs < 0 || treasury < spurs) {
            return false;
        }
        treasury -= spurs;
        dirty();
        return true;
    }

    public void deposit(long spurs) {
        if (spurs <= 0) {
            return;
        }
        treasury += spurs;
        dirty();
    }

    public int colour() {
        return colour;
    }

    public void setColour(int rgb) {
        this.colour = rgb & 0xFFFFFF;
        dirty();
    }

    public long foundedTick() {
        return foundedTick;
    }

    // ---- territory ------------------------------------------------------------------
    //
    // THE NATION'S DRAWN SHAPE ON THE MAP, and nothing else. Decided 2026-11-22: it is a
    // drawing, not a claim — it grants no rights, blocks nobody, and the only rules on it
    // are that it must enclose the nation's own colonies and must not overlap another
    // nation's (TerritoryService.validate). The colonies' chunk-exact Minecolonies borders
    // stay the "useful" layer; this is the political blob drawn around them.

    public boolean hasDrawnTerritory() {
        return territory.length >= 6;
    }

    // A copy: callers hand it to a network payload or a geometry routine, and neither may
    // mutate the saved shape.
    public int[] territory() {
        return territory.clone();
    }

    public String territoryDim() {
        return territoryDim;
    }

    public void setTerritory(int[] points, String dimension) {
        this.territory = points.clone();
        this.territoryDim = dimension;
        dirty();
    }

    public void clearTerritory() {
        this.territory = new int[0];
        this.territoryDim = "";
        dirty();
    }

    private List<Integer> territoryList() {
        final List<Integer> out = new ArrayList<>(territory.length);
        for (int v : territory) {
            out.add(v);
        }
        return out;
    }
}
