package org.example.ai.autofill;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Crude RU/UZ word matching: grammatical endings differ ("стул" / "стулья"), the beginning does not. */
final class SearchWords {
    private static final int STEM = 4;

    private SearchWords() { }

    static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("['’‘ʻʼ`]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** Descriptive words only. Sizes and grades such as 40, А4 or М400 do not name a product. */
    static List<String> of(String value) {
        List<String> words = new ArrayList<>();
        for (String word : normalize(value).split(" ")) {
            if (word.length() >= 3 && word.chars().noneMatch(Character::isDigit)) words.add(word);
        }
        return words;
    }

    static boolean similar(String a, String b) {
        int common = 0, shortest = Math.min(a.length(), b.length());
        while (common < shortest && a.charAt(common) == b.charAt(common)) common++;
        if (common == shortest) return a.length() == b.length() || shortest >= STEM && Math.max(a.length(), b.length()) - common <= 4;
        return common >= STEM && a.length() - common <= 3 && b.length() - common <= 3;
    }

    static boolean anySimilar(List<String> words, String text) {
        List<String> found = of(text);
        return words.stream().anyMatch(word -> found.stream().anyMatch(other -> similar(word, other)));
    }
}
