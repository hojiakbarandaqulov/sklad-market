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
    private record Row(String field, String code, String ru, String uz, String search, String position, int length) {
        CodeOption option(boolean uzbek) {
            return new CodeOption(field, code, uzbek && !uz.isBlank() ? uz : ru,
                    field.equals("enkt") ? "ENKT 2026-01-27" : "Stat.uz", null);
        }
    }

    private record Hit(Row row, double score) { }
    private record Name(String normalized, String folded, int length, CodeOption option) { }
    private static final Pattern ALL_KINDS = Pattern.compile("\\s*\\((?:barcha|всех|все) [^)]*\\)\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final int NAMES = 8, NATIVE_NAMES = 5, LONG_NAME = 5;
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Row>> positions = new HashMap<>();
    private final TreeMap<String, List<Integer>> words = new TreeMap<>();
    private final List<Name> names = new ArrayList<>();
    private final TreeMap<String, List<Integer>> nameWords = new TreeMap<>();
    private final TreeMap<String, List<Integer>> foldedWords = new TreeMap<>();
    private final Map<String, String> russian = new HashMap<>();

    public ProductReference() throws IOException {
        try (var input = getClass().getResourceAsStream("/seller-codes.tsv.gz");
             var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(input), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                String field = parts[3].isEmpty() ? "enkt" : "skp";
                String text = String.join(" ", parts[1], parts[2], String.join(" ", List.of(parts).subList(4, parts.length)));
                var terms = new LinkedHashSet<>(SearchWords.of(text));
                Row row = new Row(field, parts[0], parts[1], parts[2], SearchWords.normalize(text), parts[3],
                        SearchWords.of(parts[1]).size());
                for (String term : terms) words.computeIfAbsent(term, key -> new ArrayList<>()).add(rows.size());
                rows.add(row);
                addName(row, parts[1], row.position.isEmpty());
                if (parts.length > 5) {
                    addName(row, parts[4], true);
                    addName(row, parts[5], true);
                    if (!parts[4].isBlank() && !parts[5].isBlank())
                        russian.putIfAbsent(SearchWords.normalize(productName(parts[5])), productName(parts[4]));
                }
                if (!row.position.isEmpty()) positions.computeIfAbsent(row.position, key -> new ArrayList<>()).add(row);
            }
        }
    }

    public List<CodeOption> byMxik(String mxik, boolean uzbek) {
        if (!CodeOption.valid("mxik", mxik)) return List.of();
        return positions.getOrDefault(mxik.substring(0, 11), List.of()).stream()
                .map(row -> row.option(uzbek)).distinct().limit(8).toList();
    }

    private void addName(Row row, String text, boolean product) {
        // A statistical group title ("other goods, not listed elsewhere") is not something a seller would pick.
        if (!product || text.isBlank() || text.length() > 160) return;
        String name = productName(text), normalized = SearchWords.normalize(name), folded = SearchWords.fold(name);
        if (normalized.isEmpty()) return;
        index(nameWords, normalized);
        index(foldedWords, folded);
        names.add(new Name(normalized, folded, normalized.split(" ").length, new CodeOption(row.field, row.code, name,
                row.option(false).source(), null)));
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
        return Optional.ofNullable(russian.get(SearchWords.normalize(uzbek)));
    }

    /** Product names for the list shown while the seller types. The last word may be unfinished. */
    public List<CodeOption> names(String input) {
        String query = SearchWords.normalize(input);
        if (query.length() < 3) return List.of();
        List<Name> same = names(query, nameWords, Name::normalized);
        // Russian names already cover a Russian query. Anything else may be spelled in the other alphabet.
        List<Name> other = !same.isEmpty() && query.codePoints().anyMatch(ProductReference::cyrillic) ? List.of()
                : names(SearchWords.fold(input), foldedWords, Name::folded).stream().filter(name -> !same.contains(name)).toList();
        int first = Math.max(NATIVE_NAMES, NAMES - other.size());
        return Stream.concat(same.stream().limit(first), other.stream()).limit(NAMES).map(Name::option).toList();
    }

    private static boolean cyrillic(int letter) {
        return Character.UnicodeScript.of(letter) == Character.UnicodeScript.CYRILLIC;
    }

    private List<Name> names(String query, TreeMap<String, List<Integer>> index, Function<Name, String> text) {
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
        var unique = new HashSet<String>();
        return found.stream().map(names::get)
                .sorted(Comparator.comparing((Name name) -> name.length > LONG_NAME)
                        .thenComparing(name -> !text.apply(name).startsWith(query))
                        .thenComparing(Name::length).thenComparing(name -> name.normalized.length())
                        .thenComparing(name -> !name.option.field().equals("enkt")).thenComparing(Name::normalized)
                        .thenComparing(name -> name.option.code()))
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
            boolean exact = row.ru.equalsIgnoreCase(input.strip()) || row.uz.equalsIgnoreCase(input.strip());
            // Prefer the plain product over a long name that merely mentions it.
            double score = exact ? 10 : coverage + (row.search.startsWith(query) ? .5 : 0) + 1d / (4 + row.length);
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
