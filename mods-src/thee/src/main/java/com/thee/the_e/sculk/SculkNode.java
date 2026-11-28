package com.thee.the_e.sculk;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

// One Ancient City, as the Sculk holds it.
//
// NODES ARE THE ONLY AUTHORITATIVE OBJECTS, which is the whole performance argument of
// SCULK.md and the reason this can exist on a 3-4 GB server with no world border:
//
//   *"A block-by-block spreading simulation is therefore impossible, and most sculk mods are
//   exactly that. The design is region-based, not block-based: the sculk is a number on a
//   coarse grid, and blocks are only ever cosmetic decoration placed lazily in chunks a player
//   is already standing in."*
//
// So coverage is DERIVED: a chunk is sculk-held if it falls inside `radius(mass)` of a node. No
// per-chunk store, nothing to migrate, nothing lost if a cache is dropped. There are tens of
// these in a played-in world, not thousands, and every loop in this system iterates nodes.
//
// MUTABLE, UNLIKE Settlement'S RECORDS. Mass changes on a schedule and on every strike against
// a Heart; a record would mean rebuilding and re-inserting the node for each, and the owning
// SculkData would have to be told every time. The codec below is still a plain record-style
// codec — the mutability is internal.
public final class SculkNode {

    public static final Codec<SculkNode> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(SculkNode::dimension),
            BlockPos.CODEC.fieldOf("pos").forGetter(SculkNode::pos),
            Codec.LONG.optionalFieldOf("mass", 0L).forGetter(SculkNode::mass),
            // THE MOST MASS THIS NODE EVER HELD, which is what the kill lump is priced on.
            // Persisted, because a siege runs over sessions and a restart must not reset what
            // the node had grown to. Defaults to 0, so an old save simply prices its first
            // kill on current mass - the pre-1.28.0 behaviour, which is the safe migration.
            Codec.LONG.optionalFieldOf("peak_mass", 0L).forGetter(SculkNode::peakMass),
            Codec.BOOL.optionalFieldOf("dormant", false).forGetter(SculkNode::dormant),
            Codec.LONG.optionalFieldOf("grown_tick", 0L).forGetter(SculkNode::grownTick),
            // CONTRIBUTIONS PERSIST, because a Heart is worn down over sessions and the lump
            // on its destruction is split by them. SCULK.md: *"Assaults are hard on purpose
            // and are the natural cooperative objective… Contributions are tracked the way
            // Works Orders track deliveries."* A siege that spans a week has to remember who
            // showed up on the Monday.
            Codec.LONG.optionalFieldOf("stamina", 0L).forGetter(SculkNode::stamina),
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, Codec.LONG)
                    .optionalFieldOf("contributions", Map.of())
                    .forGetter(SculkNode::contributions)
    ).apply(instance, SculkNode::new));

    private final ResourceKey<Level> dimension;
    private final BlockPos pos;
    private long mass;
    // Never decreases while the node is alive. Reset only when a dormant node is re-seeded,
    // because that is a new infestation and should be priced as what it grows to, not as what
    // the last one was.
    private long peakMass;
    private boolean dormant;
    private long grownTick;
    // What this city can SPEND. Mass is the ground it holds; stamina is its capacity
    // to act - to push the border out, and to put mobs in the field.
    //
    // Deliberately a second resource rather than reusing mass. Mass is territory and
    // shrinks when players cut the sculk back; stamina is income earned by being
    // contested. Collapsing them would mean fighting a city made it weaker at exactly
    // the moment it is supposed to fight back hardest.
    private long stamina;

    private final Map<UUID, Long> contributions = new LinkedHashMap<>();

    SculkNode(ResourceKey<Level> dimension, BlockPos pos, long mass, long peakMass,
            boolean dormant, long grownTick, long stamina, Map<UUID, Long> contributions) {
        this.stamina = stamina;
        this.dimension = dimension;
        this.pos = pos;
        this.mass = mass;
        this.peakMass = Math.max(peakMass, mass);
        this.dormant = dormant;
        this.grownTick = grownTick;
        this.contributions.putAll(contributions);
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    // The city's origin. Doubles as the node's identity: two nodes never share a position in
    // one dimension, so there is no separate uuid to keep in sync with the world.
    public BlockPos pos() {
        return pos;
    }

    public long stamina() {
        return stamina;
    }

    // Income. Never negative, and capped by the caller - an uncapped pool would let a
    // city bank decades of quiet and then spend it all at once.
    void addStamina(long amount, long cap) {
        stamina = Math.max(0L, Math.min(cap, stamina + amount));
    }

    // Spends if it can afford it, and says whether it did. Callers must branch on
    // this rather than assuming - that is the whole point of a budget.
    boolean spend(long amount) {
        if (amount <= 0L || stamina < amount) {
            return false;
        }
        stamina -= amount;
        return true;
    }

    public long mass() {
        return mass;
    }

    public long peakMass() {
        return peakMass;
    }

    public boolean dormant() {
        return dormant;
    }

    public long grownTick() {
        return grownTick;
    }

    public Map<UUID, Long> contributions() {
        return Map.copyOf(contributions);
    }

    // ---- mutation, package-private so only SculkService drives it -------------------

    // THE PEAK IS TRACKED HERE AND NOWHERE ELSE, deliberately. Every path that feeds a node
    // goes through this setter - the growth cycle, a death in the field, `/sculk feed`,
    // `/sculk seed`, a re-seed - so no caller has to remember, and a path added later cannot
    // forget. That is the whole reason the lump's price lives on a derived number rather than
    // on a `stage` field somebody has to maintain.
    void setMass(long value) {
        this.mass = Math.max(0L, value);
        this.peakMass = Math.max(this.peakMass, this.mass);
    }

    // A re-seeded node starts its own history. See the field comment.
    void resetPeak() {
        this.peakMass = this.mass;
    }

    void setDormant(boolean value) {
        this.dormant = value;
    }

    void setGrownTick(long value) {
        this.grownTick = value;
    }

    void addContribution(UUID player, long amount) {
        if (player == null || amount <= 0L) {
            return;
        }
        contributions.merge(player, amount, Long::sum);
    }

    void clearContributions() {
        contributions.clear();
    }

    // Total mass this node has ever had taken off it by players. The denominator for splitting
    // the lump on a kill.
    long contributedTotal() {
        long total = 0L;
        for (long amount : contributions.values()) {
            total += amount;
        }
        return total;
    }

    // A stable, readable name for commands, logs and map markers. Derived rather than stored:
    // the position IS the identity, so a name field could disagree with it.
    public String describe() {
        return "node " + pos.getX() + "," + pos.getZ() + " in " + dimension.location();
    }

    Map<UUID, Long> mutableContributions() {
        return new HashMap<>(contributions);
    }
}
