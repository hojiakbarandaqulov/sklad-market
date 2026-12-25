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
import java.util.TreeMap;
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
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Row>> positions = new HashMap<>();
    private final TreeMap<String, List<Integer>> words = new TreeMap<>();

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
                if (!row.position.isEmpty()) positions.computeIfAbsent(row.position, key -> new ArrayList<>()).add(row);
            }
        }
    }

    public List<CodeOption> byMxik(String mxik, boolean uzbek) {
        if (!CodeOption.valid("mxik", mxik)) return List.of();
        return positions.getOrDefault(mxik.substring(0, 11), List.of()).stream()
                .map(row -> row.option(uzbek)).distinct().limit(8).toList();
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
