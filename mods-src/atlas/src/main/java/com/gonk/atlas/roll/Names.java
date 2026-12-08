package com.gonk.atlas.roll;

import com.gonk.atlas.geo.Hash;

// Generated place names. A continent gets a proper name ("Kaldria"); a region gets a proper name
// plus a noun that fits its main biome ("Varrow Pines", "Osk Sands"). Deterministic from the
// atlas seed, so a region's name never changes.
public final class Names {
    private static final String[] ONSET = {"k", "v", "th", "dr", "m", "s", "br", "al", "or", "c",
            "n", "t", "g", "h", "ess", "l", "r", "z", "kh", "ver", "ost", "f", "w", "y"};
    private static final String[] VOWEL = {"a", "e", "i", "o", "u", "ae", "ia", "ei", "ou", "y",
            "a", "e", "o"};
    private static final String[] CODA = {"", "", "n", "r", "l", "th", "s", "nd", "rn", "sk", "m",
            "ld", "x", "rr", "v"};
    private static final String[] CONTINENT_END = {"ia", "or", "ar", "heim", "mar", "os", "ane",
            "ea", "und", "ica", "eth", "ora"};

    private Names() {
    }

    public static String continent(long seed, int i, int j) {
        for (int attempt = 0; ; attempt++) {
            final String name = continentName(seed, i, j, attempt);
            if (attempt >= 8 || !blocked(name.toLowerCase())) {
                return name;
            }
        }
    }

    private static String continentName(long seed, int i, int j, int attempt) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 3, i, j) ^ Hash.mix(attempt));
        final StringBuilder s = new StringBuilder();
        final int syllables = 1 + rng.nextInt(2);
        for (int k = 0; k < syllables; k++) {
            s.append(ONSET[rng.nextInt(ONSET.length)]).append(VOWEL[rng.nextInt(VOWEL.length)])
                    .append(CODA[rng.nextInt(CODA.length)]);
        }
        s.append(CONTINENT_END[rng.nextInt(CONTINENT_END.length)]);
        return cap(s.toString());
    }

    // Syllable output that reads as a word nobody wants on a map. Rerolled.
    private static final java.util.Set<String> BLOCKED = java.util.Set.of("lol", "lel", "kek", "fag", "nig",
            "cum", "sex", "ass", "tit", "poo", "wee", "nazi", "rape", "anus", "dik", "kok", "fuk", "shit",
            "yy", "would");

    public static String region(long seed, int i, int j, int region, String biomePath) {
        for (int attempt = 0; ; attempt++) {
            final String name = regionName(seed, i, j, region + attempt * 16, biomePath);
            final String word = name.substring(0, name.indexOf(' ')).toLowerCase();
            if (attempt >= 8 || !blocked(word)) {
                return name;
            }
        }
    }

    private static boolean blocked(String word) {
        for (String b : BLOCKED) {
            if (word.equals(b) || (b.length() >= 3 && word.contains(b))) {
                return true;
            }
        }
        return false;
    }

    private static String regionName(long seed, int i, int j, int region, String biomePath) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 4, i, j) ^ Hash.mix(region + 91));
        final StringBuilder s = new StringBuilder();
        s.append(ONSET[rng.nextInt(ONSET.length)]).append(VOWEL[rng.nextInt(VOWEL.length)])
                .append(CODA[rng.nextInt(CODA.length)]);
        if (rng.nextDouble() < 0.5) {
            s.append(VOWEL[rng.nextInt(VOWEL.length)]).append(CODA[1 + rng.nextInt(CODA.length - 1)]);
        }
        final String[] nouns = nouns(biomePath);
        return cap(s.toString()) + " " + nouns[rng.nextInt(nouns.length)];
    }

    // A sea (#58): a proper name plus a noun from its sea type ("Varrow Shoals"), or "Sea".
    public static String sea(long seed, int i, int j, java.util.List<String> nouns) {
        for (int attempt = 0; ; attempt++) {
            final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 23, i, j) ^ Hash.mix(attempt + 7));
            final StringBuilder s = new StringBuilder();
            s.append(ONSET[rng.nextInt(ONSET.length)]).append(VOWEL[rng.nextInt(VOWEL.length)])
                    .append(CODA[rng.nextInt(CODA.length)]);
            if (rng.nextDouble() < 0.4) {
                s.append(VOWEL[rng.nextInt(VOWEL.length)]).append(CODA[1 + rng.nextInt(CODA.length - 1)]);
            }
            final String noun = nouns.isEmpty() ? "Sea" : nouns.get(rng.nextInt(nouns.size()));
            if (attempt >= 8 || !blocked(s.toString().toLowerCase())) {
                return cap(s.toString()) + " " + noun;
            }
        }
    }

    // A great river, a tributary or an inland sea (#100): a proper name said to be what it is ("River
    // Varrow", "Osk Beck", "Lake Thial"). `index` is its place in the continent's network.
    private static final String[] RIVER = {"River %s", "%s River", "%s River", "The %s", "%s Water", "%s River"};
    private static final String[] STREAM = {"%s Creek", "%s Brook", "%s Beck", "%s Burn", "%s Run", "%s Creek"};
    private static final String[] MERE = {"Lake %s", "%s Mere", "Sea of %s", "%s Sea", "Loch %s", "Lake %s"};

    public static String river(long seed, int i, int j, int index, String kind) {
        final String[] forms = kind.equals("river") ? RIVER : kind.equals("tributary") ? STREAM : MERE;
        for (int attempt = 0; ; attempt++) {
            final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 29, i, j) ^ Hash.mix(index * 131L + attempt + 11));
            final StringBuilder s = new StringBuilder();
            s.append(ONSET[rng.nextInt(ONSET.length)]).append(VOWEL[rng.nextInt(VOWEL.length)])
                    .append(CODA[rng.nextInt(CODA.length)]);
            if (rng.nextDouble() < 0.35) {
                s.append(VOWEL[rng.nextInt(VOWEL.length)]).append(CODA[1 + rng.nextInt(CODA.length - 1)]);
            }
            final String form = forms[rng.nextInt(forms.length)];
            if (attempt >= 8 || !blocked(s.toString().toLowerCase())) {
                return String.format(form, cap(s.toString()));
            }
        }
    }

    // An island chain (#98), named as a continent is but said to be islands: "Thial Islands",
    // "Isles of Drum", "Kael Archipelago". (i, j) is the chain's plate address.
    private static final String[] CHAIN = {"Islands", "Isles", "Archipelago", "Chain", "Keys", "Islands", "Isles"};

    public static String chain(long seed, int i, int j) {
        for (int attempt = 0; ; attempt++) {
            final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 31, i, j) ^ Hash.mix(attempt + 3));
            final StringBuilder s = new StringBuilder();
            s.append(ONSET[rng.nextInt(ONSET.length)]).append(VOWEL[rng.nextInt(VOWEL.length)])
                    .append(CODA[rng.nextInt(CODA.length)]);
            if (rng.nextDouble() < 0.5) {
                s.append(VOWEL[rng.nextInt(VOWEL.length)]).append(CODA[1 + rng.nextInt(CODA.length - 1)]);
            }
            final boolean of = rng.nextDouble() < 0.2;
            final String noun = CHAIN[rng.nextInt(CHAIN.length)];
            if (attempt >= 8 || !blocked(s.toString().toLowerCase())) {
                return of ? "Isles of " + cap(s.toString()) : cap(s.toString()) + " " + noun;
            }
        }
    }

    // One island of a chain: a proper name and a word for the island, by its size and climate
    // ("Varrow Cay", "Osk Atoll", "Meth Skerry", "Brael Island"). `radius` in blocks; temperature
    // 0 (frozen) to 4 (hot).
    public static String island(long seed, int i, int j, int region, double radius, int temperature) {
        final String[] nouns;
        if (radius < 190) {
            nouns = temperature <= 1 ? new String[] {"Skerry", "Holm", "Islet", "Rock"}
                    : temperature >= 3 ? new String[] {"Cay", "Key", "Atoll", "Islet"}
                    : new String[] {"Islet", "Holm", "Cay", "Key"};
        } else if (radius < 330) {
            nouns = temperature <= 1 ? new String[] {"Isle", "Holm", "Island"}
                    : temperature >= 3 ? new String[] {"Isle", "Atoll", "Island"}
                    : new String[] {"Isle", "Island", "Eyot"};
        } else {
            nouns = new String[] {"Island", "Isle", "Island"};
        }
        for (int attempt = 0; ; attempt++) {
            final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 32, i, j) ^ Hash.mix(region + attempt * 16 + 57));
            final StringBuilder s = new StringBuilder();
            s.append(ONSET[rng.nextInt(ONSET.length)]).append(VOWEL[rng.nextInt(VOWEL.length)])
                    .append(CODA[rng.nextInt(CODA.length)]);
            if (rng.nextDouble() < 0.5) {
                s.append(VOWEL[rng.nextInt(VOWEL.length)]).append(CODA[1 + rng.nextInt(CODA.length - 1)]);
            }
            if (attempt >= 8 || !blocked(s.toString().toLowerCase())) {
                return cap(s.toString()) + " " + nouns[rng.nextInt(nouns.length)];
            }
        }
    }

    private static String[] nouns(String path) {
        final String p = path == null ? "" : path;
        if (has(p, "badlands", "mesa", "canyon")) return new String[] {"Mesas", "Badlands", "Reds"};
        if (has(p, "desert", "dune", "sand", "outback")) return new String[] {"Sands", "Dunes", "Wastes"};
        if (has(p, "savanna", "shrub", "steppe", "scrub")) return new String[] {"Veld", "Savanna", "Plains"};
        if (has(p, "jungle", "rainforest", "tropic")) return new String[] {"Wilds", "Jungle", "Tangle"};
        if (has(p, "swamp", "mangrove", "bog", "marsh", "fen", "wetland", "bayou")) return new String[] {"Mire", "Fens", "Marsh"};
        if (has(p, "snow", "frozen", "ice", "tundra", "glacier", "cold")) return new String[] {"Frost", "Tundra", "Snows"};
        if (has(p, "taiga", "pine", "spruce", "conifer", "boreal", "redwood")) return new String[] {"Pines", "Taiga", "Spruces"};
        if (has(p, "cherry", "blossom", "lavender", "flower", "orchard")) return new String[] {"Blossoms", "Gardens", "Bloom"};
        if (has(p, "mushroom", "fungal")) return new String[] {"Isles", "Spores"};
        if (has(p, "peak", "mountain", "slope", "highland", "crag", "alp", "cliff", "grove")) return new String[] {"Heights", "Peaks", "Highlands"};
        if (has(p, "magical", "eerie", "taint", "mystic", "enchant")) return new String[] {"Reach", "Hollows", "Veil"};
        if (has(p, "dark_forest", "woodland", "forest", "wood", "birch", "oak", "maple", "aspen")) return new String[] {"Weald", "Woods", "Forest"};
        if (has(p, "plains", "meadow", "field", "prairie", "grassland", "pasture")) return new String[] {"Fields", "Downs", "Plains"};
        return new String[] {"Lands", "Reach", "Expanse"};
    }

    // What kind of land a region mostly is, in a word, for the continent card's one-line region
    // summaries. Same buckets as the name nouns above, so a region called "... Pines" reads
    // "Taiga" - and a renamed region still says what it is.
    public static String kind(String biomePath) {
        final String p = biomePath == null ? "" : biomePath;
        if (has(p, "badlands", "mesa", "canyon")) return "Badlands";
        if (has(p, "desert", "dune", "sand", "outback")) return "Desert";
        if (has(p, "savanna", "shrub", "steppe", "scrub")) return "Savanna";
        if (has(p, "jungle", "rainforest", "tropic")) return "Jungle";
        if (has(p, "swamp", "mangrove", "bog", "marsh", "fen", "wetland", "bayou")) return "Wetland";
        if (has(p, "snow", "frozen", "ice", "tundra", "glacier", "cold")) return "Snowy";
        if (has(p, "taiga", "pine", "spruce", "conifer", "boreal", "redwood")) return "Taiga";
        if (has(p, "cherry", "blossom", "lavender", "flower", "orchard")) return "Flowery";
        if (has(p, "mushroom", "fungal")) return "Mushroom";
        if (has(p, "peak", "mountain", "slope", "highland", "crag", "alp", "cliff", "grove")) return "Mountains";
        if (has(p, "magical", "eerie", "taint", "mystic", "enchant")) return "Magical";
        if (has(p, "dark_forest", "woodland", "forest", "wood", "birch", "oak", "maple", "aspen")) return "Forest";
        if (has(p, "plains", "meadow", "field", "prairie", "grassland", "pasture")) return "Plains";
        return "Mixed";
    }

    private static boolean has(String path, String... keys) {
        for (String k : keys) {
            if (path.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
