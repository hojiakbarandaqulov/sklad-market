package org.example.ai.autofill;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

@Component
@Lazy
public class ProductReference {
    private record Row(String field, String code, String ru, String uz, String searchRu, String searchUz,
                       String posRu, String posUz, String position, int length) {
        CodeOption option(boolean uzbek) {
            return new CodeOption(field, code, uzbek && !uz.isBlank() ? uz : ru,
                    field.equals("enkt") ? "ENKT 2026-01-27" : "Stat.uz", null);
        }

        boolean exact(String normalizedInput) {
            return normalizedInput.equals(searchRu) || (!searchUz.isEmpty() && normalizedInput.equals(searchUz))
                    || (!posRu.isEmpty() && normalizedInput.equals(posRu))
                    || (!posUz.isEmpty() && normalizedInput.equals(posUz));
        }

        boolean startsWith(String query) {
            return searchRu.startsWith(query) || (!searchUz.isEmpty() && searchUz.startsWith(query))
                    || (!posRu.isEmpty() && posRu.startsWith(query))
                    || (!posUz.isEmpty() && posUz.startsWith(query));
        }
    }

    private record Hit(Row row, double score) { }
    private record Name(String normalized, String folded, int length, boolean uzbek, CodeOption option) { }
    private record RankedName(Name name, int matchRank) { }
    private static final Pattern ALL_KINDS = Pattern.compile("\\s*\\((?:barcha|всех|все) [^)]*\\)\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern STAT_GROUP_UZ = Pattern.compile("(?:guruhlarga|kiritilmagan|tashqari|^boshqa\\b|;)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern UZ_INFLECTION = Pattern.compile("^(?:lar|lari|larga|larning|i|si|ni|ning|ga|da|li)$");
    private static final Pattern RU_INFLECTION = Pattern.compile(
            "^(?:а|я|о|е|ы|и|у|ю|ов|ев|ей|ам|ям|ах|ях|ом|ем|ый|ий|ой|ая|яя|ое|ее|ые|ие|ых|их)$");
    private static final int NAMES = 8, NATIVE_NAMES = 5, LONG_NAME = 5;
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Row>> positions = new HashMap<>();
    private final TreeMap<String, List<Integer>> words = new TreeMap<>();
    private final TreeMap<String, List<Integer>> foldedSearchWords = new TreeMap<>();
    private final List<Name> names = new ArrayList<>();
    private final TreeMap<String, List<Integer>> nameWords = new TreeMap<>();
    private final TreeMap<String, List<Integer>> foldedWords = new TreeMap<>();
    private final Map<String, String> russian = new HashMap<>();
    private final Map<String, String> russianFolded = new HashMap<>();

    public ProductReference() throws IOException {
        try (var input = getClass().getResourceAsStream("/seller-codes.tsv.gz");
             var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(input), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                String field = parts[3].isEmpty() ? "enkt" : "skp";
                String text = String.join(" ", parts[1], parts[2], String.join(" ", List.of(parts).subList(4, parts.length)));
                String posRu = parts.length > 4 ? SearchWords.normalize(productName(parts[4])) : "";
                String posUz = parts.length > 5 ? SearchWords.normalize(productName(parts[5])) : "";
                Row row = new Row(field, parts[0], parts[1], parts[2], SearchWords.normalize(parts[1]),
                        SearchWords.normalize(parts[2]), posRu, posUz, parts[3], SearchWords.of(parts[1]).size());
                int rowIndex = rows.size();
                var terms = new LinkedHashSet<>(SearchWords.of(text));
                var foldedTerms = new LinkedHashSet<String>();
                for (String term : terms) {
                    words.computeIfAbsent(term, key -> new ArrayList<>()).add(rowIndex);
                    String folded = SearchWords.foldNormalized(term);
                    if (folded.length() >= 3 && foldedTerms.add(folded))
                        foldedSearchWords.computeIfAbsent(folded, key -> new ArrayList<>()).add(rowIndex);
                }
                rows.add(row);
                if (row.position.isEmpty()) {
                    addName(row, parts[1], false);
                } else {
                    if (!parts[2].isBlank() && parts[2].length() <= 65 && !STAT_GROUP_UZ.matcher(parts[2]).find()) {
                        addName(row, parts[2], true);
                    }
                    if (!parts[1].isBlank() && !parts[2].isBlank()) {
                        addRussianTwin(parts[2], parts[1]);
                    }
                    if (parts.length > 5) {
                        addName(row, parts[4], false);
                        addName(row, parts[5], true);
                        if (!parts[4].isBlank() && !parts[5].isBlank()) {
                            addRussianTwin(parts[5], parts[4]);
                        }
                    }
                }
                if (!row.position.isEmpty()) positions.computeIfAbsent(row.position, key -> new ArrayList<>()).add(row);
            }
        }
        indexUzbekCompounds();
    }

    private void addRussianTwin(String uzbekTitle, String russianTitle) {
        String uz = productName(uzbekTitle), ru = productName(russianTitle);
        String normUz = SearchWords.normalize(uz), foldUz = SearchWords.foldNormalized(normUz);
        if (!normUz.isEmpty() && !ru.isBlank()) {
            russian.putIfAbsent(normUz, ru);
            russianFolded.putIfAbsent(foldUz, ru);
        }
    }

    // Allows Uzbek compound nouns like "Portlandsement" or "Termoqog'oz" to appear for "sement" / "qog'oz".
    private void indexUzbekCompounds() {
        Set<String> standalone = Set.copyOf(nameWords.keySet());
        for (int i = 0; i < names.size(); i++) {
            Name name = names.get(i);
            if (!name.uzbek || name.length != 1 || name.normalized.length() < 8) continue;
            String word = name.normalized;
            for (int cut = 3; cut <= word.length() - 5; cut++) {
                String tail = word.substring(cut);
                if (standalone.contains(tail)) {
                    nameWords.computeIfAbsent(tail, key -> new ArrayList<>()).add(i);
                    foldedWords.computeIfAbsent(SearchWords.fold(tail), key -> new ArrayList<>()).add(i);
                    break;
                }
            }
        }
    }

    public List<CodeOption> byMxik(String mxik, boolean uzbek) {
        if (!CodeOption.valid("mxik", mxik)) return List.of();
        return positions.getOrDefault(mxik.substring(0, 11), List.of()).stream()
                .map(row -> row.option(uzbek)).distinct().limit(8).toList();
    }

    private void addName(Row row, String text, boolean uzbek) {
        // A statistical group title ("other goods, not listed elsewhere") is not something a seller would pick.
        if (text.isBlank() || text.length() > 160) return;
        String name = productName(text), normalized = SearchWords.normalize(name), folded = SearchWords.foldNormalized(normalized);
        if (normalized.isEmpty()) return;
        index(nameWords, normalized);
        index(foldedWords, folded);
        names.add(new Name(normalized, folded, normalized.split(" ").length, uzbek,
                new CodeOption(row.field, row.code, name, row.option(uzbek).source(), null)));
    }

    private void index(TreeMap<String, List<Integer>> index, String text) {
        for (String word : new LinkedHashSet<>(List.of(text.split(" "))))
            index.computeIfAbsent(word, key -> new ArrayList<>()).add(names.size());
    }

    // "Stullar (barcha turdagi)" is a catalogue title. The seller sells "Stullar".
    private static String productName(String title) {
        return ALL_KINDS.matcher(title.strip()).replaceFirst("");
    }

    /** The official Russian twin of an Uzbek catalogue name: online classifiers understand it far better. */
    public Optional<String> russian(String uzbek) {
        String normalized = SearchWords.normalize(uzbek);
        String direct = russian.get(normalized);
        if (direct != null) return Optional.of(direct);
        return Optional.ofNullable(russianFolded.get(SearchWords.fold(uzbek)));
    }

    /** Product names for the list shown while the seller types. The last word may be unfinished. */
    public List<CodeOption> names(String input) {
        return names(input, false);
    }

    /** Language-aware product names for the list shown while the seller types. */
    public List<CodeOption> names(String input, boolean uzbek) {
        String query = SearchWords.normalize(input);
        if (query.length() < 3) return List.of();
        if (uzbek) {
            var picked = new ArrayList<Name>();
            var seen = new HashSet<String>();
            for (Name name : names(query, nameWords, Name::normalized, Boolean.TRUE)) {
                if (seen.add(name.normalized)) picked.add(name);
            }
            if (picked.size() < NAMES) {
                for (Name name : names(SearchWords.fold(input), foldedWords, Name::folded, Boolean.TRUE)) {
                    if (seen.add(name.normalized)) picked.add(name);
                    if (picked.size() == NAMES) break;
                }
            }
            if (picked.size() < NAMES) {
                for (Name name : names(SearchWords.fold(input), foldedWords, Name::folded, Boolean.FALSE)) {
                    if (seen.add(name.normalized)) picked.add(name);
                    if (picked.size() == NAMES) break;
                }
            }
            return picked.stream().limit(NAMES).map(Name::option).toList();
        }
        List<Name> same = names(query, nameWords, Name::normalized, null);
        // Russian names already cover a Russian query. Anything else may be spelled in the other alphabet.
        List<Name> other = !same.isEmpty() && query.codePoints().anyMatch(ProductReference::cyrillic) ? List.of()
                : names(SearchWords.fold(input), foldedWords, Name::folded, null).stream().filter(name -> !same.contains(name)).toList();
        int first = Math.max(NATIVE_NAMES, NAMES - other.size());
        return Stream.concat(same.stream().limit(first), other.stream()).limit(NAMES).map(Name::option).toList();
    }

    private static boolean cyrillic(int letter) {
        return Character.UnicodeScript.of(letter) == Character.UnicodeScript.CYRILLIC;
    }

    private static int matchRank(String query, String candidate, boolean uzbek) {
        String[] cwords = candidate.split(" ");
        int worst = 0;
        for (String qw : query.split(" ")) {
            int best = 3;
            for (String cw : cwords) {
                int rank;
                if (cw.equals(qw)) {
                    rank = 0;
                } else if (cw.startsWith(qw)) {
                    String rem = cw.substring(qw.length());
                    rank = (uzbek ? UZ_INFLECTION : RU_INFLECTION).matcher(rem).matches() ? 1 : 2;
                } else if (uzbek && qw.length() >= 5 && cw.endsWith(qw) && cw.length() - qw.length() >= 3) {
                    rank = cwords.length == 1 ? 0 : 1;
                } else if (qw.length() > 4 && SearchWords.similar(qw, cw)) {
                    rank = 1;
                } else {
                    rank = 3;
                }
                if (rank < best) best = rank;
            }
            if (best > worst) worst = best;
        }
        return worst;
    }

    private List<Name> names(String query, TreeMap<String, List<Integer>> index, Function<Name, String> text, Boolean onlyUzbek) {
        Set<Integer> found = null;
        for (String word : query.split(" ")) {
            var matches = new HashSet<Integer>();
            index.subMap(word, word + Character.MAX_VALUE).values().forEach(matches::addAll);
            if (word.length() > 4) {
                for (var entry : index.subMap(stem(word), stem(word) + Character.MAX_VALUE).entrySet())
                    if (SearchWords.similar(word, entry.getKey())) matches.addAll(entry.getValue());
            }
            if (found == null) found = matches;
            else found.retainAll(matches);
        }
        if (found == null || found.isEmpty()) return List.of();
        var unique = new HashSet<String>();
        return found.stream().map(names::get)
                .filter(name -> onlyUzbek == null || name.uzbek == onlyUzbek)
                .map(name -> new RankedName(name, matchRank(query, text.apply(name), name.uzbek)))
                .sorted(Comparator.comparing((RankedName rn) -> rn.name.length > LONG_NAME)
                        .thenComparing(rn -> !text.apply(rn.name).equals(query))
                        .thenComparingInt(RankedName::matchRank)
                        .thenComparing(rn -> {
                            String candidate = text.apply(rn.name);
                            return !candidate.startsWith(query) && !(rn.name.uzbek && candidate.endsWith(query));
                        })
                        .thenComparing(rn -> rn.name.length)
                        .thenComparing(rn -> rn.name.normalized.length())
                        .thenComparing(rn -> !rn.name.option.field().equals("enkt"))
                        .thenComparing(rn -> rn.name.normalized)
                        .thenComparing(rn -> rn.name.option.code()))
                .map(RankedName::name)
                .filter(name -> unique.add(name.normalized)).limit(NAMES).toList();
    }

    /** The instant shortlist. Unknown words (brands, grades) lower a score but do not hide the product. */
    public List<CodeOption> search(String input, boolean uzbek) {
        String query = SearchWords.normalize(input);
        if (query.length() < 3) return List.of();
        Map<Integer, Double> matched = new HashMap<>();
        double wanted = 0;
        for (String word : new LinkedHashSet<>(SearchWords.of(input))) {
            var found = new HashSet<Integer>();
            for (var entry : words.subMap(stem(word), stem(word) + Character.MAX_VALUE).entrySet()) {
                if (SearchWords.similar(word, entry.getKey())) found.addAll(entry.getValue());
            }
            if (found.isEmpty()) {
                String folded = SearchWords.fold(word);
                if (folded.length() >= 3) {
                    for (var entry : foldedSearchWords.subMap(stem(folded), stem(folded) + Character.MAX_VALUE).entrySet()) {
                        if (SearchWords.similar(folded, entry.getKey())) found.addAll(entry.getValue());
                    }
                }
            }
            if (found.isEmpty()) continue;
            double weight = 1 + Math.log((double) rows.size() / found.size());
            wanted += weight;
            for (int row : found) matched.merge(row, weight, Double::sum);
        }
        if (matched.isEmpty() && input.chars().anyMatch(Character::isDigit)) {
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).code.startsWith(input.strip())) matched.put(i, 1d);
            wanted = 1;
        }
        Map<String, Hit> hits = new HashMap<>();
        for (var entry : matched.entrySet()) {
            Row row = rows.get(entry.getKey());
            double coverage = entry.getValue() / wanted;
            if (coverage < .5) continue;
            boolean exact = row.exact(query);
            // Prefer the plain product over a long name that merely mentions it.
            double score = exact ? 10 : coverage + (row.startsWith(query) ? .5 : 0) + 1d / (4 + row.length);
            hits.merge(row.code, new Hit(row, score), (a, b) -> a.score >= b.score ? a : b);
        }
        var result = new ArrayList<CodeOption>();
        for (String field : List.of("enkt", "skp")) {
            hits.values().stream().filter(hit -> hit.row.field.equals(field))
                    .sorted(Comparator.comparingDouble(Hit::score).reversed().thenComparing(hit -> hit.row.code))
                    .limit(5).map(hit -> hit.row.option(uzbek)).forEach(result::add);
        }
        return result;
    }

    private static String stem(String word) {
        return word.substring(0, Math.min(word.length(), 4));
    }
}
