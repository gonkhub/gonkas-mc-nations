package com.gonk.atlas.roll;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;

// What each region rolled: its ores, mobs, stone, wild plants and trees. Deterministic from (atlas seed, plate,
// region) and the config, so a region's roll never changes once the world exists, and nothing
// has to be saved. Rebuilt from config at every server start.
public final class RegionRolls {

    public record OreDef(String name, ResourceLocation icon, List<ResourceLocation> features) {
    }

    public record MobDef(ResourceLocation entity, int weight, int min, int max, Set<String> tags) {
        boolean fits(int temperature, int humidity) {
            return fitsClimate(tags, temperature, humidity);
        }
    }

    // The climate tags every pool shares. All of an entry's tags must hold. `nothot` and
    // `notcold` (added in 1.2.0 for trees and plants) exist because tags AND together, so
    // "temperate or cold" cannot otherwise be said.
    static boolean fitsClimate(Set<String> tags, int temperature, int humidity) {
        for (String tag : tags) {
            final boolean ok = switch (tag) {
                case "hot" -> temperature >= 3;
                case "cold" -> temperature <= 1;
                case "temperate" -> temperature == 2;
                case "nothot" -> temperature <= 2;
                case "notcold" -> temperature >= 2;
                case "dry" -> humidity <= 1;
                case "wet" -> humidity >= 3;
                default -> true;
            };
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    // A wild plant: the placed features that grow it. `icon` is the item the map shows.
    public record PlantDef(String name, ResourceLocation icon, List<ResourceLocation> features, Set<String> tags) {
    }

    // As OrePick: `multiplier` is how many times over its features place in the region.
    public record PlantPick(PlantDef plant, int multiplier, boolean abundant) {
    }

    // A tree type, recognised by its trunk block(s). `substitute` is the configured feature grown
    // in place of a tree the region did not roll. The first trunk block doubles as the map icon.
    public record TreeDef(String name, List<ResourceLocation> trunks, ResourceLocation substitute, int weight,
            Set<String> tags) {
    }

    // `multiplier` is how many times over the ore's features place: the configured rolled
    // multiplier normally, the abundant multiplier when that roll hit.
    public record OrePick(OreDef ore, int multiplier, boolean abundant) {
    }

    // A stone the region can roll. `tags` limit it by climate, as for mobs.
    public record StoneDef(ResourceLocation id, Block block, int weight, Set<String> tags) {
        boolean fits(int temperature, int humidity) {
            return new MobDef(id, weight, 1, 1, tags).fits(temperature, humidity);
        }
    }

    public record MobPick(MobDef mob, boolean abundant) {
    }

    // `stone` is null where the stone pool is empty or turned off: plain stone stays.
    // `trees` holds only what the region rolled from the pool; the universal trees are on top,
    // unless `universalTrees` is false (a preset with "oak": false). `preset` is null for a
    // region that rolled none.
    public record Roll(List<OrePick> ores, List<MobPick> monsters, List<MobPick> creatures, StoneDef stone,
            List<PlantPick> plants, List<TreeDef> trees, RegionPresets.Preset preset, boolean universalTrees,
            Effects effects, List<String> traits) {
        public OrePick ore(String name) {
            for (OrePick p : ores) {
                if (p.ore.name.equals(name)) {
                    return p;
                }
            }
            return null;
        }

        public PlantPick plant(String name) {
            for (PlantPick p : plants) {
                if (p.plant.name.equals(name)) {
                    return p;
                }
            }
            return null;
        }

        public boolean hasTree(TreeDef tree) {
            return trees.contains(tree);
        }
    }

    private final long seed;
    private final Map<String, OreDef> ores;
    private final List<String> tier1;
    private final List<String> tier2;
    private final List<String> extra;
    private final List<StoneDef> stones;
    private final List<MobDef> monsters;
    private final List<MobDef> creatures;
    private List<PlantDef> plants;
    private List<TreeDef> trees;
    private List<TreeDef> universalTrees;
    private final RuleSet rules;
    private volatile RuleBook book;
    private volatile RegionRolls[] versions;
    private final Set<ResourceLocation> managedMonsters = new HashSet<>();
    private final Set<ResourceLocation> managedCreatures = new HashSet<>();
    private final ConcurrentHashMap<Long, Roll> cache = new ConcurrentHashMap<>();
    private final RegionPresets presets;

    // The predicates say whether a placed feature / configured feature exists in this world's
    // registries, so plants and trees from mods that are not installed are never rolled: a
    // region must not promise a plant that cannot grow.
    // One rules version's rolls. `canonical` is the current version's instance (null when this IS
    // it): pool entries with the same name are taken from it, so a frozen continent's trees and
    // plants are the very objects the feature index was built from.
    private RegionRolls(long seed, Predicate<ResourceLocation> placedExists, Predicate<ResourceLocation> configuredExists,
            RuleSet rules, RegionRolls canonical) {
        this.seed = seed;
        this.rules = rules;
        this.presets = new RegionPresets(seed, rules.presetsJson());
        this.ores = new LinkedHashMap<>();
        for (String line : rules.list("oreDefinitions")) {
            final String[] parts = line.split("=");
            final List<ResourceLocation> features = new ArrayList<>();
            for (String f : parts[2].split(",")) {
                features.add(ResourceLocation.parse(f.trim()));
            }
            ores.put(parts[0].trim(), new OreDef(parts[0].trim(), ResourceLocation.parse(parts[1].trim()),
                    List.copyOf(features)));
        }
        this.tier1 = known(rules.list("tier1"));
        this.tier2 = known(rules.list("tier2"));
        this.extra = known(rules.list("extra"));
        this.stones = rules.b("stoneEnabled") ? parseStones(rules.list("stones")) : List.of();
        this.monsters = parseMobs(rules.list("monsters"));
        this.creatures = parseMobs(rules.list("creatures"));
        monsters.forEach(m -> managedMonsters.add(m.entity));
        creatures.forEach(m -> managedCreatures.add(m.entity));
        this.plants = rules.b("plantsEnabled") ? parsePlants(rules.list("plants"), placedExists) : List.of();
        if (rules.b("treesEnabled")) {
            this.universalTrees = parseTrees(rules.list("treesUniversal"), configuredExists, true);
            this.trees = parseTrees(rules.list("trees"), configuredExists, false);
        } else {
            this.universalTrees = List.of();
            this.trees = List.of();
        }
        if (canonical != null) {
            this.plants = canon(this.plants, canonical.plants, PlantDef::name);
            this.trees = canon(this.trees, canonical.trees, TreeDef::name);
            this.universalTrees = canon(this.universalTrees, canonical.universalTrees, TreeDef::name);
        }
    }

    private static <T> List<T> canon(List<T> mine, List<T> theirs, java.util.function.Function<T, String> name) {
        final List<T> out = new ArrayList<>(mine.size());
        for (T t : mine) {
            T same = t;
            for (T o : theirs) {
                if (name.apply(o).equals(name.apply(t))) {
                    same = o;
                    break;
                }
            }
            out.add(same);
        }
        return List.copyOf(out);
    }

    // The current rules' rolls, with every older rules version in the book behind them (#39):
    // the object everything else uses. Calls about a frozen continent go to its own version.
    public static RegionRolls build(long seed, Predicate<ResourceLocation> placedExists,
            Predicate<ResourceLocation> configuredExists, RuleBook book) {
        final List<RuleSet> sets = book.sets();
        final RegionRolls[] all = new RegionRolls[sets.size()];
        final int cur = book.current();
        all[cur] = new RegionRolls(seed, placedExists, configuredExists, sets.get(cur), null);
        for (int k = 0; k < cur; k++) {
            all[k] = new RegionRolls(seed, placedExists, configuredExists, sets.get(k), all[cur]);
        }
        final RegionRolls top = all[cur];
        top.versions = all;
        top.book = book;
        top.presets.route(plate -> all[book.indexOf(plate)].presets);
        return top;
    }

    // The rolls a continent draws from: its frozen version's, or these.
    public RegionRolls forPlate(AtlasGeometry.Plate plate) {
        final RuleBook b = book;
        return b == null || plate == null ? this : versions[b.indexOf(plate)];
    }

    public RuleBook book() {
        return book;
    }

    public RuleSet rules() {
        return rules;
    }

    // The mechanics generation a continent has; RuleSet.LEGACY gets nothing added after 1.5.0.
    public int features(AtlasGeometry.Plate plate) {
        return forPlate(plate).rules.features();
    }

    public double oreAbsentChance(AtlasGeometry.Plate plate) {
        return forPlate(plate).rules.d("oreAbsentChance");
    }

    public int mobAbundantMultiplier(AtlasGeometry.Plate plate) {
        return forPlate(plate).rules.i("mobAbundantMultiplier");
    }

    private static List<PlantDef> parsePlants(List<? extends String> lines, Predicate<ResourceLocation> exists) {
        final List<PlantDef> out = new ArrayList<>();
        for (String line : lines) {
            final String[] p = line.split("=");
            try {
                final List<ResourceLocation> features = new ArrayList<>();
                for (String f : p[2].split(",")) {
                    final ResourceLocation id = ResourceLocation.parse(f.trim());
                    if (exists.test(id)) {
                        features.add(id);
                    }
                }
                if (features.isEmpty()) {
                    Atlas.LOGGER.info("[atlas] plant '{}' has none of its features installed - skipped", p[0].trim());
                    continue;
                }
                out.add(new PlantDef(p[0].trim(), ResourceLocation.parse(p[1].trim()), List.copyOf(features),
                        p.length > 3 ? tags(p[3]) : Set.of()));
            } catch (RuntimeException e) {
                Atlas.LOGGER.warn("[atlas] bad plant entry '{}' - ignored ({})", line, e.toString());
            }
        }
        return List.copyOf(out);
    }

    // A tree is kept when at least one of its trunk blocks exists. Its substitute may be missing
    // (then a universal tree grows in its place elsewhere) - the gate still works without it.
    private static List<TreeDef> parseTrees(List<? extends String> lines, Predicate<ResourceLocation> configuredExists,
            boolean universal) {
        final List<TreeDef> out = new ArrayList<>();
        for (String line : lines) {
            final String[] p = line.split("=");
            try {
                final List<ResourceLocation> trunks = new ArrayList<>();
                for (String t : p[1].split(",")) {
                    final ResourceLocation id = ResourceLocation.parse(t.trim());
                    if (BuiltInRegistries.BLOCK.containsKey(id)) {
                        trunks.add(id);
                    }
                }
                if (trunks.isEmpty()) {
                    Atlas.LOGGER.info("[atlas] tree '{}' has no installed trunk block - skipped", p[0].trim());
                    continue;
                }
                ResourceLocation substitute = ResourceLocation.parse(p[2].trim());
                if (!configuredExists.test(substitute)) {
                    Atlas.LOGGER.warn("[atlas] tree '{}' names configured feature {}, which does not exist - "
                            + "it will still be gated, but never grown as a substitute", p[0].trim(), substitute);
                    substitute = null;
                }
                final int weight = universal ? 1 : Integer.parseInt(p[3].trim());
                if (weight > 0) {
                    out.add(new TreeDef(p[0].trim(), List.copyOf(trunks), substitute, weight,
                            !universal && p.length > 4 ? tags(p[4]) : Set.of()));
                }
            } catch (RuntimeException e) {
                Atlas.LOGGER.warn("[atlas] bad tree entry '{}' - ignored ({})", line, e.toString());
            }
        }
        return List.copyOf(out);
    }

    private static Set<String> tags(String s) {
        return Set.copyOf(Arrays.stream(s.split(",")).map(String::trim).filter(t -> !t.isEmpty()).toList());
    }

    public List<PlantDef> plants() {
        return plants;
    }

    public List<TreeDef> trees() {
        return trees;
    }

    public List<TreeDef> universalTrees() {
        return universalTrees;
    }

    private List<String> known(List<? extends String> names) {
        final List<String> out = new ArrayList<>();
        for (String n : names) {
            if (ores.containsKey(n)) {
                out.add(n);
            } else {
                Atlas.LOGGER.warn("[atlas] ore tier lists '{}', which has no definition - ignored", n);
            }
        }
        return out;
    }

    private static List<MobDef> parseMobs(List<? extends String> lines) {
        final List<MobDef> out = new ArrayList<>();
        for (String line : lines) {
            final String[] p = line.split(",");
            if (p.length < 4) {
                Atlas.LOGGER.warn("[atlas] bad mob entry '{}' - ignored", line);
                continue;
            }
            try {
                out.add(new MobDef(ResourceLocation.parse(p[0].trim()), Integer.parseInt(p[1].trim()),
                        Integer.parseInt(p[2].trim()), Integer.parseInt(p[3].trim()),
                        Set.copyOf(Arrays.stream(p, 4, p.length).map(String::trim).toList())));
            } catch (RuntimeException e) {
                Atlas.LOGGER.warn("[atlas] bad mob entry '{}' - ignored ({})", line, e.toString());
            }
        }
        return List.copyOf(out);
    }

    private static List<StoneDef> parseStones(List<? extends String> lines) {
        final List<StoneDef> out = new ArrayList<>();
        for (String line : lines) {
            final String[] p = line.split(",");
            try {
                final ResourceLocation id = ResourceLocation.parse(p[0].trim());
                final int weight = p.length > 1 ? Integer.parseInt(p[1].trim()) : 1;
                // Skipped rather than failing, so the pool can name stones from optional mods.
                if (!BuiltInRegistries.BLOCK.containsKey(id)) {
                    Atlas.LOGGER.info("[atlas] stone pool lists {}, which is not installed - skipped", id);
                    continue;
                }
                if (weight > 0) {
                    out.add(new StoneDef(id, BuiltInRegistries.BLOCK.get(id), weight,
                            Set.copyOf(Arrays.stream(p, Math.min(2, p.length), p.length).map(String::trim).toList())));
                }
            } catch (RuntimeException e) {
                Atlas.LOGGER.warn("[atlas] bad stone entry '{}' - ignored ({})", line, e.toString());
            }
        }
        return List.copyOf(out);
    }

    public Map<String, OreDef> ores() {
        return ores;
    }

    public boolean managesMonster(ResourceLocation id) {
        return managedMonsters.contains(id);
    }

    public boolean managesCreature(ResourceLocation id) {
        return managedCreatures.contains(id);
    }

    public RegionPresets presets() {
        return presets;
    }

    // The climate band a region generates and rolls with: its preset's, if it set one.
    public int temperature(AtlasGeometry.Plate plate, int region) {
        final RegionRolls v = forPlate(plate);
        if (v != this) {
            return v.temperature(plate, region);
        }
        final RegionPresets.Preset p = presets.at(plate, region);
        return p != null && p.temperature() != null ? p.temperature() : plate.temperature()[region];
    }

    public int humidity(AtlasGeometry.Plate plate, int region) {
        final RegionRolls v = forPlate(plate);
        if (v != this) {
            return v.humidity(plate, region);
        }
        final RegionPresets.Preset p = presets.at(plate, region);
        return p != null && p.humidity() != null ? p.humidity() : plate.humidity()[region];
    }

    public Roll roll(AtlasGeometry.Plate plate, int region) {
        final RegionRolls v = forPlate(plate);
        if (v != this) {
            return v.roll(plate, region);
        }
        final long key = Hash.of(plate.i(), plate.j(), region);
        return cache.computeIfAbsent(key, k -> compute(plate, region));
    }

    // THE ORE ROLL, as specified: a region takes up to three ores, one or two from each tier,
    // and sometimes fewer. 15% of regions get one ore, 30% two, 55% three.
    //   3 ores: two tier-1 and one tier-2, or one tier-1 and two tier-2 (even odds)
    //   2 ores: one of each (60%), both tier-1 (20%), both tier-2 (20%)
    //   1 ore:  from either tier (even odds)
    // So "copper, diamond, lapis" and "iron, gold, emerald" are both possible rolls. Every
    // rolled ore then has its own chance to come up abundant.
    private Roll compute(AtlasGeometry.Plate plate, int region) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 2, plate.i(), plate.j()) ^ Hash.mix(region + 17));
        final double n = rng.nextDouble();
        int t1;
        int t2;
        if (n < 0.15) {
            final boolean first = rng.nextDouble() < 0.5;
            t1 = first ? 1 : 0;
            t2 = first ? 0 : 1;
        } else if (n < 0.45) {
            final double s = rng.nextDouble();
            t1 = s < 0.6 ? 1 : s < 0.8 ? 2 : 0;
            t2 = 2 - t1;
        } else {
            final boolean moreT1 = rng.nextDouble() < 0.5;
            t1 = moreT1 ? 2 : 1;
            t2 = 3 - t1;
        }
        final List<OrePick> ores = new ArrayList<>();
        // Ores come up abundant more often on the frontier (#99).
        final double abundant = Math.min(1, rules.d("oreAbundantChance") * presets.frontier(plate).oreAbundant());
        final int mult = rules.i("oreAbundantMultiplier");
        final int base = rules.i("oreRolledMultiplier");
        for (String name : pick(rng, tier1, t1)) {
            final boolean a = rng.nextDouble() < abundant;
            ores.add(new OrePick(this.ores.get(name), a ? mult : base, a));
        }
        for (String name : pick(rng, tier2, t2)) {
            final boolean a = rng.nextDouble() < abundant;
            ores.add(new OrePick(this.ores.get(name), a ? mult : base, a));
        }

        // A preset's climate, where it sets one, is what every pool below is filtered by.
        final int temperature = temperature(plate, region);
        final int humidity = humidity(plate, region);
        final List<MobPick> m = mobs(rng, monsters, temperature, humidity,
                rules.i("monstersMin"), rules.i("monstersMax"));
        final List<MobPick> c = mobs(rng, creatures, temperature, humidity,
                rules.i("creaturesMin"), rules.i("creaturesMax"));

        // Everything above draws from `rng` exactly as atlas 1.0.0 did, so regions keep the
        // vanilla ores and mobs they rolled then. What 1.1.0 added draws from streams of its own.
        final Hash.Seq extraRng = new Hash.Seq(Hash.of(seed, 3, plate.i(), plate.j()) ^ Hash.mix(region + 29));
        final int lo = Math.min(rules.i("extraMin"), rules.i("extraMax"));
        final int hi = Math.max(rules.i("extraMin"), rules.i("extraMax"));
        for (String name : pick(extraRng, extra, lo + extraRng.nextInt(hi - lo + 1))) {
            final boolean a = extraRng.nextDouble() < abundant;
            ores.add(new OrePick(this.ores.get(name), a ? mult : base, a));
        }

        final Hash.Seq stoneRng = new Hash.Seq(Hash.of(seed, 4, plate.i(), plate.j()) ^ Hash.mix(region + 41));

        // 1.2.0: plants and trees, each on a stream of its own, so they leave every earlier roll
        // exactly as it was.
        final Hash.Seq plantRng = new Hash.Seq(Hash.of(seed, 5, plate.i(), plate.j()) ^ Hash.mix(region + 53));
        final List<PlantDef> eligiblePlants = new ArrayList<>();
        for (PlantDef p : plants) {
            if (fitsClimate(p.tags(), temperature, humidity)) {
                eligiblePlants.add(p);
            }
        }
        final int plo = Math.min(rules.i("plantsMin"), rules.i("plantsMax"));
        final int phi = Math.max(rules.i("plantsMin"), rules.i("plantsMax"));
        final double plantAbundant = rules.d("plantAbundantChance");
        final int plantMult = rules.i("plantAbundantMultiplier");
        final List<PlantPick> plantPicks = new ArrayList<>();
        for (PlantDef p : pick(plantRng, eligiblePlants, plo + plantRng.nextInt(phi - plo + 1))) {
            final boolean a = plantRng.nextDouble() < plantAbundant;
            plantPicks.add(new PlantPick(p, a ? plantMult : 1, a));
        }

        final Hash.Seq treeRng = new Hash.Seq(Hash.of(seed, 6, plate.i(), plate.j()) ^ Hash.mix(region + 67));
        final int tlo = Math.min(rules.i("treesMin"), rules.i("treesMax"));
        final int thi = Math.max(rules.i("treesMin"), rules.i("treesMax"));
        final List<TreeDef> treePicks = trees(treeRng, temperature, humidity, tlo + treeRng.nextInt(thi - tlo + 1));

        final Roll normal = new Roll(List.copyOf(ores), m, c, stone(stoneRng, temperature, humidity),
                List.copyOf(plantPicks), treePicks, null, true, Effects.NONE, List.of());
        final RegionPresets.Preset preset = presets.at(plate, region);
        final Roll rolled = preset == null ? normal : themed(normal, preset, plate, region);
        // 1.6.0 (#40, #41): effects, traits and intruders - never on the starter continent, never on
        // a continent frozen on the LEGACY rules.
        if (rules.features() < RuleSet.CURRENT || RegionPresets.starter(plate)) {
            return rolled;
        }
        Effects effects = preset == null ? Effects.NONE : preset.effects();
        final List<String> traitNames = new ArrayList<>();
        if (preset == null) {
            for (RegionPresets.Trait t : presets.traitsAt(plate, region, temperature, humidity)) {
                effects = effects.merge(t.effects());
                traitNames.add(t.name());
            }
            final String intruder = presets.intruderAt(plate, region, temperature, humidity);
            if (intruder != null) {
                effects = effects.merge(new Effects(List.of(), 1, List.of(), 1, 1, 1, 0, 1, List.of(), List.of(),
                        List.of(intruder), presets.intruderRate()));
            }
        }
        List<PlantPick> plantsOut = rolled.plants();
        if (effects.plantDensity() != 1) {
            final List<PlantPick> out = new ArrayList<>();
            for (PlantPick p : plantsOut) {
                final int times = (int) Math.round(p.multiplier() * effects.plantDensity());
                out.add(new PlantPick(p.plant(), Math.max(effects.plantDensity() > 0 ? 1 : 0, times), p.abundant()));
            }
            plantsOut = List.copyOf(out);
        }
        return new Roll(rolled.ores(), rolled.monsters(), rolled.creatures(), rolled.stone(), plantsOut, rolled.trees(),
                rolled.preset(), rolled.universalTrees(), effects, List.copyOf(traitNames));
    }

    // A preset region: the normal roll above (already drawn with the preset's climate), with each
    // part the preset names replaced by the preset's list. Draws only from a stream of its own.
    private Roll themed(Roll normal, RegionPresets.Preset p, AtlasGeometry.Plate plate, int region) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 9, plate.i(), plate.j()) ^ Hash.mix(region + 113));
        final int base = rules.i("oreRolledMultiplier");
        final int oreMult = rules.i("oreAbundantMultiplier");
        List<OrePick> ores = normal.ores();
        if (!p.ores().isEmpty()) {
            final List<OrePick> out = new ArrayList<>();
            for (String entry : p.ores()) {
                final boolean a = entry.endsWith("!");
                final OreDef def = this.ores.get(a ? entry.substring(0, entry.length() - 1) : entry);
                if (def != null) {
                    out.add(new OrePick(def, a ? oreMult : base, a));
                }
            }
            ores = List.copyOf(out);
        }
        StoneDef stone = normal.stone();
        if (!p.stones().isEmpty()) {
            final List<ResourceLocation> ids = new ArrayList<>();
            for (String s : p.stones()) {
                final ResourceLocation id = ResourceLocation.tryParse(s);
                if (id != null && BuiltInRegistries.BLOCK.containsKey(id)) {
                    ids.add(id);
                }
            }
            if (!ids.isEmpty()) {
                final ResourceLocation id = ids.get(rng.nextInt(ids.size()));
                stone = new StoneDef(id, BuiltInRegistries.BLOCK.get(id), 1, Set.of());
            }
        }
        final List<MobPick> monsters = p.monsters().isEmpty() ? normal.monsters() : presetMobs(p.monsters());
        final List<MobPick> creatures = p.creatures().isEmpty() ? normal.creatures() : presetMobs(p.creatures());
        List<PlantPick> plantPicks = normal.plants();
        if (!p.plants().isEmpty()) {
            final int mult = rules.i("plantAbundantMultiplier");
            final List<PlantPick> out = new ArrayList<>();
            for (String entry : p.plants()) {
                final boolean a = entry.endsWith("!");
                final String name = a ? entry.substring(0, entry.length() - 1) : entry;
                for (PlantDef d : plants) {
                    if (d.name().equals(name)) {
                        out.add(new PlantPick(d, a ? mult : 1, a));
                    }
                }
            }
            plantPicks = List.copyOf(out);
        }
        List<TreeDef> treePicks = normal.trees();
        if (!p.trees().isEmpty()) {
            final List<TreeDef> out = new ArrayList<>();
            for (String name : p.trees()) {
                for (TreeDef d : trees) {
                    if (d.name().equals(name)) {
                        out.add(d);
                    }
                }
            }
            treePicks = List.copyOf(out);
        }
        return new Roll(ores, monsters, creatures, stone, plantPicks, treePicks, p, p.oak(), Effects.NONE, List.of());
    }

    // A preset's own mob list: every entry, none drawn away. An "abundant" tag marks abundant.
    private static List<MobPick> presetMobs(List<String> lines) {
        final List<MobPick> out = new ArrayList<>();
        for (MobDef d : parseMobs(lines)) {
            if (BuiltInRegistries.ENTITY_TYPE.containsKey(d.entity())) {
                out.add(new MobPick(d, d.tags().contains("abundant")));
            }
        }
        return List.copyOf(out);
    }

    // Weighted draw without replacement from the trees the region's climate allows.
    private List<TreeDef> trees(Hash.Seq rng, int temperature, int humidity, int count) {
        final List<TreeDef> eligible = new ArrayList<>();
        for (TreeDef t : trees) {
            if (fitsClimate(t.tags(), temperature, humidity)) {
                eligible.add(t);
            }
        }
        final List<TreeDef> out = new ArrayList<>();
        while (out.size() < count && !eligible.isEmpty()) {
            int total = 0;
            for (TreeDef t : eligible) {
                total += t.weight();
            }
            int r = rng.nextInt(total);
            for (int k = 0; k < eligible.size(); k++) {
                r -= eligible.get(k).weight();
                if (r < 0) {
                    out.add(eligible.remove(k));
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    private StoneDef stone(Hash.Seq rng, int temperature, int humidity) {
        final List<StoneDef> eligible = new ArrayList<>();
        int total = 0;
        for (StoneDef d : stones) {
            if (d.fits(temperature, humidity)) {
                eligible.add(d);
                total += d.weight();
            }
        }
        if (total <= 0) {
            return null;
        }
        int r = rng.nextInt(total);
        for (StoneDef d : eligible) {
            r -= d.weight();
            if (r < 0) {
                return d;
            }
        }
        return null;
    }

    private static <T> List<T> pick(Hash.Seq rng, List<T> from, int count) {
        final List<T> pool = new ArrayList<>(from);
        final List<T> out = new ArrayList<>();
        while (out.size() < count && !pool.isEmpty()) {
            out.add(pool.remove(rng.nextInt(pool.size())));
        }
        return out;
    }

    private List<MobPick> mobs(Hash.Seq rng, List<MobDef> pool, int temperature, int humidity,
            int min, int max) {
        final List<MobDef> eligible = new ArrayList<>();
        for (MobDef d : pool) {
            if (d.fits(temperature, humidity)) {
                eligible.add(d);
            }
        }
        final int lo = Math.min(min, max);
        final int count = lo + rng.nextInt(Math.max(min, max) - lo + 1);
        final double abundant = rules.d("mobAbundantChance");
        final List<MobPick> out = new ArrayList<>();
        for (MobDef d : pick(rng, eligible, count)) {
            out.add(new MobPick(d, rng.nextDouble() < abundant));
        }
        return List.copyOf(out);
    }
}
