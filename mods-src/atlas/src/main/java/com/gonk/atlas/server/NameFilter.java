package com.gonk.atlas.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.AtlasConfig;

// The words a player may not put in a place name (1.40.0, gonkhub/gonkas-mc-nations#146). A name is
// on every player's map and on the public web map.
//
// A name is read the way a person reads it before it is looked at: accents and the lookalike
// letters of other alphabets become plain ones, digits become the letters they stand for, dots,
// hyphens and apostrophes go, and letters spelled out one by one become a word. A letter repeated
// more often than in the listed word still matches it; a letter repeated LESS often does not, which
// is what keeps the river Niger off the list.
//
// Listed words match whole words ("=") or anywhere inside one ("*"). Most are "=", because places
// are called Scunthorpe.
public final class NameFilter {
    private static final String FILE = "/atlas/name_filter.txt";
    private static final String DIGITS = "oizeasgtbg";
    // Cyrillic and Greek letters drawn like Latin ones, and what they are drawn like.
    private static final String LOOKALIKE = "\u0430\u0435\u043e\u0440\u0441\u0443\u0445\u0456\u0458\u043a\u043c\u0442"
            + "\u0432\u043d\u0455\u0501\u0261\u03b1\u03bf\u03b9\u03ba\u03bd\u03c1\u03c4\u03c5\u03c7\u0131\u0142";
    private static final String PLAIN = "aeopcyxijkmtbhsdgaoikvptuxil";

    private static List<String> shipped;

    private NameFilter() {
    }

    public static boolean blocks(String name) {
        if (!AtlasConfig.NAME_FILTER.get()) {
            return false;
        }
        final List<String> rules = new ArrayList<>(shipped());
        for (String extra : AtlasConfig.NAME_BLOCKED.get()) {
            rules.add(extra);
        }
        return blocks(name, rules);
    }

    // `rules` as in the file, in plain text; one with neither mark is a whole word.
    public static boolean blocks(String name, List<String> rules) {
        final List<String> words = words(name);
        for (String rule : rules) {
            final boolean anywhere = rule.startsWith("*");
            final String word = plain(anywhere || rule.startsWith("=") ? rule.substring(1) : rule);
            if (word.isEmpty()) {
                continue;
            }
            final Pattern p = pattern(word, anywhere);
            for (String w : words) {
                if (anywhere ? p.matcher(w).find() : p.matcher(w).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    // Each run of a letter in the word, at least that many times: "book" is b+o{2,}k+.
    private static Pattern pattern(String word, boolean anywhere) {
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < word.length();) {
            int j = i;
            while (j < word.length() && word.charAt(j) == word.charAt(i)) {
                j++;
            }
            b.append(word.charAt(i)).append('{').append(j - i).append(",}");
            i = j;
        }
        return Pattern.compile(anywhere ? b.toString() : b + "s*");
    }

    // The name's words in plain letters. Letters standing alone, one after another, are one word.
    private static List<String> words(String name) {
        final List<String> out = new ArrayList<>();
        final StringBuilder spelled = new StringBuilder();
        for (String part : name.split("\\s+")) {
            final String w = plain(part);
            if (w.length() == 1) {
                spelled.append(w);
                continue;
            }
            if (spelled.length() > 0) {
                out.add(spelled.toString());
                spelled.setLength(0);
            }
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        if (spelled.length() > 0) {
            out.add(spelled.toString());
        }
        return out;
    }

    private static String plain(String text) {
        final String flat = Normalizer.normalize(text, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < flat.length(); i++) {
            final char c = flat.charAt(i);
            final int like = LOOKALIKE.indexOf(c);
            if (like >= 0) {
                b.append(PLAIN.charAt(like));
            } else if (c >= '0' && c <= '9') {
                b.append(DIGITS.charAt(c - '0'));
            } else if (Character.isLetter(c)) {
                b.append(c);
            }
        }
        return b.toString();
    }

    public static synchronized List<String> shipped() {
        if (shipped != null) {
            return shipped;
        }
        final List<String> out = new ArrayList<>();
        try (InputStream in = NameFilter.class.getResourceAsStream(FILE)) {
            if (in == null) {
                throw new IOException("not in the jar");
            }
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                if (!line.isBlank() && !line.startsWith("#")) {
                    out.add(rot13(line.strip()));
                }
            }
        } catch (IOException e) {
            Atlas.LOGGER.error("[atlas] could not read {}; only the configured words are blocked in names", FILE, e);
        }
        shipped = List.copyOf(out);
        return shipped;
    }

    private static String rot13(String text) {
        final StringBuilder b = new StringBuilder();
        for (char c : text.toCharArray()) {
            b.append(c >= 'a' && c <= 'z' ? (char) ('a' + (c - 'a' + 13) % 26) : c);
        }
        return b.toString();
    }
}
