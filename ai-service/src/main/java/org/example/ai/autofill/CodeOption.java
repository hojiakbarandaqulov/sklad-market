package org.example.ai.autofill;

import java.util.Map;
import java.util.regex.Pattern;

/** Public reference data only. A candidate never certifies a seller's particular product. */
public record CodeOption(String field, String code, String name, String source, String unit) {
    private static final Map<String, Pattern> FORMATS = Map.of(
            "enkt", Pattern.compile("\\d{2}\\.\\d{2}\\.\\d{2}\\.\\d{3}-\\d{5}"),
            "skp", Pattern.compile("\\d{2}\\.\\d{2}\\.\\d{2}\\.\\d"),
            "mxik", Pattern.compile("\\d{17}"),
            "tnved", Pattern.compile("\\d{10}"));

    public static boolean valid(String field, String code) {
        return field != null && code != null && FORMATS.containsKey(field) && FORMATS.get(field).matcher(code).matches();
    }
}
