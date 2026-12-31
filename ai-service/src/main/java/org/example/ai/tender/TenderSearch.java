package org.example.ai.tender;

import java.util.Arrays;

final class TenderSearch {
    private TenderSearch() { }
    static String normalize(String value) {
        String ru = "абвгдеёзийклмнопрстуфхцчшщъыьэюя";
        String[] latin = {"a","b","v","g","d","e","e","z","i","y","k","l","m","n","o","p","r","s","t","u","f","x","s","ch","sh","sh","","i","","e","yu","ya"};
        StringBuilder result = new StringBuilder();
        for (char letter : value.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            int index = ru.indexOf(letter);
            result.append(index < 0 ? String.valueOf(letter) : latin[index]);
        }
        // Bir xil mahsulotning lotin-kirill yozuvlari umumiy ko'rinishga keltiriladi.
        return result.toString().replace("ж", "zh").replace('қ','k').replace('ғ','g').replace('ҳ','x').replace('ў','o')
                .replace('q', 'k').replace('h', 'x').replace("ts", "s")
                .replaceAll("['’‘ʻʼ]", "").replaceAll("[^\\p{L}\\p{N}.-]+", " ")
                .replaceAll("(?<=\\p{L})(?:ami|ov|lari|lar|a|i|y)\\b", "").strip();
    }
    static boolean matches(TenderService.Card card, String[] terms) {
        var lot = card.lot();
        StringBuilder text = new StringBuilder();
        text.append(lot.title()).append(' ').append(lot.description()).append(' ')
                .append(lot.number()).append(' ').append(lot.buyer()).append(' ')
                .append(lot.region()).append(' ').append(lot.source());
        for (var line : lot.lines()) {
            text.append(' ').append(line.name()).append(' ').append(line.altName())
                    .append(' ').append(line.codes().values());
        }
        for (var hit : card.hits()) {
            text.append(' ').append(hit.product()).append(' ').append(hit.line().name())
                    .append(' ').append(hit.line().altName()).append(' ').append(hit.line().codes().values());
        }
        String normalized = normalize(text.toString());
        return Arrays.stream(terms).allMatch(normalized::contains);
    }
}
