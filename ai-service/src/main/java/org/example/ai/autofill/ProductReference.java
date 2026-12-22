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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

@Component
@Lazy
public class ProductReference {
    private record Row(String field, String code, String ru, String uz, String search, String position) {
        CodeOption option(boolean uzbek) {
            return new CodeOption(field, code, uzbek && !uz.isBlank() ? uz : ru,
                    field.equals("enkt") ? "ENKT 2026-01-27" : "Stat.uz", null);
        }
    }

    private record Hit(Row row, int score) { }
    private final List<Row> rows = new ArrayList<>();
    private final Map<String, List<Row>> positions = new HashMap<>();

    public ProductReference() throws IOException {
        try (var input = getClass().getResourceAsStream("/seller-codes.tsv.gz");
             var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(input), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                String field = parts[3].isEmpty() ? "enkt" : "skp";
                Row row = new Row(field, parts[0], parts[1], parts[2],
                        normalize(String.join(" ", parts)), parts[3]);
                rows.add(row);
                if (!row.position.isEmpty()) positions.computeIfAbsent(row.position, key -> new ArrayList<>()).add(row);
            }
        }
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("['’‘ʻʼ`]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    public List<CodeOption> byMxik(String mxik, boolean uzbek) {
        if (!CodeOption.valid("mxik", mxik)) return List.of();
        return positions.getOrDefault(mxik.substring(0, 11), List.of()).stream()
                .map(row -> row.option(uzbek)).distinct().limit(8).toList();
    }

    public List<CodeOption> search(String input, boolean uzbek) {
        String query = normalize(input);
        if (query.length() < 3) return List.of();
        String[] terms = query.split(" ");
        String word = " " + query;
        Map<String, Hit> hits = new LinkedHashMap<>();
        for (Row row : rows) {
            int score = score(row, query, word, terms, input);
            if (score < 0) continue;
            Hit old = hits.get(row.code);
            if (old == null || old.score > score) hits.put(row.code, new Hit(row, score));
        }
        var result = new ArrayList<CodeOption>();
        for (String field : List.of("enkt", "skp")) {
            hits.values().stream().filter(hit -> hit.row.field.equals(field))
                    .sorted(Comparator.comparingInt(Hit::score).thenComparingInt(hit -> hit.row.ru.length()))
                    .limit(5).map(hit -> hit.row.option(uzbek)).forEach(result::add);
        }
        return result;
    }

    private static int score(Row row, String query, String word, String[] terms, String input) {
        if (row.code.equals(input) || row.ru.equalsIgnoreCase(input) || row.uz.equalsIgnoreCase(input)) return 0;
        if (row.search.startsWith(query) || row.search.contains(word)) return 1;
        for (String term : terms) if (!row.search.contains(term)) return -1;
        return 2;
    }
}
