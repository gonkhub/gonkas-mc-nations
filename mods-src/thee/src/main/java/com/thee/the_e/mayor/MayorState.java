package com.thee.the_e.mayor;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;

// What the puppet mayor (gonkhub/gonkas-mc-nations#121) keeps about one colony, saved on its
// Settlement record. Everything else it needs (buildings, levels, work orders, citizens) is
// Minecolonies' and is read fresh on every think, never copied here.
//
// `enabled` only means anything for a colony with an owner: a colony nobody owns always has a
// mayor (the user's ruling, 2026-12-12). An owner switches it on and off; a take-over switches it
// off (ruled 2026-12-13, Q10).
//
// `budget` is the owner's daily figure in spurs, -1 for the config default. `spentDay`/`spent`
// are what the caravan scan has charged this colony as a buyer on that game day.
//
// `started` is the last project the mayor asked for, kept so it can tell a finished project from
// one that vanished (cancelled, broken) and cool that building down for a day. `blocked` is the
// cool-down list: a building key (hut type, or type@pos) to the game tick it may be tried again.
public final class MayorState {

    public record Project(String type, BlockPos pos, int target, long tick) {
        public static final Codec<Project> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("type").forGetter(Project::type),
                BlockPos.CODEC.fieldOf("pos").forGetter(Project::pos),
                Codec.INT.fieldOf("target").forGetter(Project::target),
                Codec.LONG.fieldOf("tick").forGetter(Project::tick)
        ).apply(instance, Project::new));
    }

    public static final Codec<MayorState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.optionalFieldOf("enabled", false).forGetter(MayorState::enabled),
            Codec.LONG.optionalFieldOf("budget", -1L).forGetter(MayorState::budgetSetting),
            Codec.LONG.optionalFieldOf("spentDay", 0L).forGetter(MayorState::spentDay),
            Codec.LONG.optionalFieldOf("spent", 0L).forGetter(MayorState::spentRaw),
            Project.CODEC.optionalFieldOf("started").forGetter(state -> Optional.ofNullable(state.started)),
            Codec.unboundedMap(Codec.STRING, Codec.LONG).optionalFieldOf("blocked", Map.of())
                    .forGetter(MayorState::blocked),
            Codec.unboundedMap(Codec.STRING, Codec.STRING.listOf()).optionalFieldOf("taught", Map.of())
                    .forGetter(MayorState::taught),
            // #134. Absent in a save from before temperaments: rolled again from the settlement id
            // (Mayor.temperament), which gives the same one.
            Codec.STRING.optionalFieldOf("temperament").forGetter(state -> Optional.ofNullable(state.temperament))
    ).apply(instance, MayorState::new));

    private boolean enabled;
    private long budget;
    private long spentDay;
    private long spent;
    @Nullable
    private Project started;
    private final Map<String, Long> blocked = new HashMap<>();
    // What the mayor taught each crafter (hut key to item ids). A recipe on this list the hut no
    // longer holds was removed by the owner, and is never taught again.
    private final Map<String, java.util.List<String>> taught = new HashMap<>();
    // The colony's temperament (#134), by its id; null until first rolled. Kept: a hand-over does
    // not change it. Only the owner choosing one does (Mayor.setTemperament).
    @Nullable
    private String temperament;

    public MayorState() {
        this(false, -1L, 0L, 0L, Optional.empty(), Map.of(), Map.of(), Optional.empty());
    }

    private MayorState(boolean enabled, long budget, long spentDay, long spent, Optional<Project> started,
            Map<String, Long> blocked, Map<String, java.util.List<String>> taught, Optional<String> temperament) {
        this.enabled = enabled;
        this.budget = budget;
        this.spentDay = spentDay;
        this.spent = spent;
        this.started = started.orElse(null);
        this.blocked.putAll(blocked);
        taught.forEach((hut, items) -> this.taught.put(hut, new java.util.ArrayList<>(items)));
        this.temperament = Temperament.byId(temperament.orElse(null)) == null ? null : temperament.get();
    }

    // The saved temperament, or null when none was saved yet.
    @Nullable
    public Temperament temperament() {
        return Temperament.byId(temperament);
    }

    // Rolls the temperament from the settlement id and keeps it, if there is none yet. True when it
    // was just rolled, so the caller saves.
    public boolean settleTemperament(java.util.UUID settlement) {
        if (temperament() != null) {
            return false;
        }
        temperament = Temperament.roll(settlement).id();
        return true;
    }

    // The owner's choice, which replaces the roll for good.
    public void setTemperament(Temperament chosen) {
        temperament = chosen.id();
    }

    public boolean enabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    // The owner's figure, -1 when unset.
    public long budgetSetting() {
        return budget;
    }

    public void setBudget(long budget) {
        this.budget = budget < 0L ? -1L : budget;
    }

    public long spentDay() {
        return spentDay;
    }

    private long spentRaw() {
        return spent;
    }

    // Spurs charged on game day `day`.
    public long spentOn(long day) {
        return day == spentDay ? spent : 0L;
    }

    public void recordSpend(long day, long spurs) {
        if (day != spentDay) {
            spentDay = day;
            spent = 0L;
        }
        spent += Math.max(0L, spurs);
    }

    @Nullable
    public Project started() {
        return started;
    }

    public void setStarted(@Nullable Project started) {
        this.started = started;
    }

    public Map<String, Long> blocked() {
        return blocked;
    }

    public boolean isBlocked(String key, long now) {
        final Long until = blocked.get(key);
        return until != null && until > now;
    }

    public void block(String key, long until) {
        blocked.put(key, until);
    }

    public Map<String, java.util.List<String>> taught() {
        return taught;
    }

    public boolean hasTaught(String hut, String item) {
        return taught.getOrDefault(hut, java.util.List.of()).contains(item);
    }

    public void recordTaught(String hut, String item) {
        final java.util.List<String> items = taught.computeIfAbsent(hut, key -> new java.util.ArrayList<>());
        if (!items.contains(item)) {
            items.add(item);
        }
    }

    // Drops cool-downs that have run out, so the list does not grow for ever.
    public void expire(long now) {
        blocked.values().removeIf(until -> until <= now);
    }

    // A take-over (Q10): the new owner is the mayor; the puppet goes off and their budget is unset.
    public void handOver() {
        enabled = false;
        budget = -1L;
        started = null;
        blocked.clear();
    }
}
