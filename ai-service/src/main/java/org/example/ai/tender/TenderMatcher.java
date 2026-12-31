package org.example.ai.tender;

import java.util.*;
import java.util.regex.Pattern;

/** A local TF-IDF retrieval model fitted to the current UZEX lines. No seller text in the shared index. */
final class TenderMatcher {
    record Product(long id, String name, String category, Map<String, String> codes) {}
    record Hit(long productId, String product, String reason, int score, TenderLot.Line line) {}
    private record Terms(Set<String> words, Set<String> specs) {}
    private record Entry(long lotId, TenderLot.Line line, Terms terms, Set<String> category, Set<String> extraSpecs) {}
    private static final Set<String> STOP = Set.of("для", "или", "при", "закупка", "поставка", "товар", "услуги",
            "прочие", "работы", "олиш", "sotib", "olish", "uchun", "xaridi", "xarid", "bilan", "and", "the", "for");
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}]+[0-9]*|[0-9]+(?:[.,][0-9]+)?");
    private static final Pattern ENDING = Pattern.compile("(?:ьями|ями|ами|ыми|ими|ого|его|ому|ему|ьев|ья|ая|яя|ое|ее|ые|ие"
            + "|ый|ий|ой|ей|ых|их|ую|юю|ов|ев|ом|ем|ам|ям|ах|ях|а|я|о|е|ы|и|у|ю|ь|lari|lar|лари|лар)$");
    private static final Pattern SERVICE = Pattern.compile("услуг|ремонт|аренд|xizmat|хизмат|tamirlash|таъмирлаш");
    private static final Map<String, String> ALIASES = aliases();
    private final Map<String, List<Integer>> postings = new HashMap<>();
    private final List<Entry> documents = new ArrayList<>();
    private final Map<String, Double> weights = new HashMap<>();

    TenderMatcher(List<TenderLot> lots) {
        for (var lot : lots) {
            if (lot.lines().isEmpty()) {
                index(lot.id(), new TenderLot.Line(lot.title(), "", lot.description(), "", Map.of()));
            } else {
                for (var line : lot.lines()) index(lot.id(), line);
            }
        }
        postings.forEach((term, ids) -> weights.put(term, 1 + Math.log((documents.size() + 1d) / (ids.size() + 1))));
    }

    private void index(long lotId, TenderLot.Line line) {
        indexText(lotId, line, line.name());
        if (line.altName() != null && !line.altName().isBlank() && !line.altName().equalsIgnoreCase(line.name())) {
            indexText(lotId, line, line.altName());
        }
    }

    private void indexText(long lotId, TenderLot.Line line, String label) {
        var terms = terms(label);
        int i = documents.size();
        documents.add(new Entry(lotId, line, terms, terms(line.category()).words(), terms(line.description()).specs()));
        for (String word : terms.words()) postings.computeIfAbsent(word, k -> new ArrayList<>()).add(i);
        line.codes().forEach((key, code) -> postings.computeIfAbsent(key + code, k -> new ArrayList<>()).add(i));
    }

    Map<Long, List<Hit>> match(List<Product> products) {
        Map<Long, List<Hit>> result = new HashMap<>();
        for (var product : products) {
            Terms query = terms(product.name());
            var category = terms(product.category()).words();
            Set<Integer> candidates = new HashSet<>();
            for (var word : query.words()) candidates.addAll(postings.getOrDefault(word, List.of()));
            product.codes().forEach((key, code) -> candidates.addAll(postings.getOrDefault(key + code, List.of())));
            Map<Long, Hit> best = new HashMap<>();
            for (int i : candidates) {
                Entry entry = documents.get(i);
                Hit hit = score(product, query, category, entry);
                if (hit != null) best.merge(entry.lotId(), hit, (a, b) -> a.score() >= b.score() ? a : b);
            }
            best.forEach((id, hit) -> result.computeIfAbsent(id, k -> new ArrayList<>()).add(hit));
        }
        result.values().forEach(hits -> hits.sort(Comparator.comparingInt(Hit::score).reversed()));
        return result;
    }

    private Hit score(Product product, Terms query, Set<String> category, Entry entry) {
        var target = entry.terms();
        if (conflict(query.specs(), target.specs(), false) || conflict(query.specs(), entry.extraSpecs(), true)) return null;
        boolean sameSpecs = !query.specs().isEmpty() && query.specs().stream()
                .allMatch(spec -> target.specs().contains(spec) || entry.extraSpecs().contains(spec));
        var codes = entry.line().codes();
        String exact = null;
        boolean related = false;
        for (var code : codes.entrySet()) {
            String own = product.codes().get(code.getKey());
            if (own == null) continue;
            if (own.equals(code.getValue())) exact = code.getKey();
            // Sibling codes are variants of one product type; another class is another product.
            else if (!productClass(own).equals(productClass(code.getValue()))) return null;
            else related |= own.split("-")[0].equals(code.getValue().split("-")[0]);
        }
        Set<String> shared = new HashSet<>(query.words());
        shared.retainAll(target.words());
        double cosine = energy(shared) / Math.max(1, Math.sqrt(energy(query.words()) * energy(target.words())));
        boolean sameCategory = !Collections.disjoint(category, entry.category());
        boolean sameName = !shared.isEmpty() && query.words().equals(target.words());
        // A single word in a long project title is weak evidence even if it is rare.
        boolean specific = sameSpecs && !shared.isEmpty() && target.words().size() <= 4;
        // "Задвижка стальная" fits a lot for "Задвижка", but not a lot for repairing one.
        boolean contained = !shared.isEmpty() && Math.max(query.words().size(), target.words().size()) <= 3
                && (shared.size() == query.words().size() || shared.size() == target.words().size())
                && !SERVICE.matcher((entry.line().name() + " " + entry.line().category()).toLowerCase(Locale.ROOT)).find();
        if (exact == null && !sameName && !specific && !contained && !(related && !shared.isEmpty())
                && (shared.size() < 2 || cosine < (sameCategory ? .53 : .63))) return null;
        // A seller-entered code may rank a result, but cannot qualify it for SMS.
        boolean strong = !shared.isEmpty() && (sameName || cosine >= .63)
                && (sameSpecs || query.specs().isEmpty() && target.specs().isEmpty() && entry.extraSpecs().isEmpty())
                && (sameSpecs || shared.size() >= 2);
        int score = strong ? (exact != null ? 100 : 90) : exact != null ? 80 : (int) Math.round(cosine * 75);
        return new Hit(product.id(), product.name(), exact == null ? "name" : exact, score, entry.line());
    }

    private static boolean conflict(Set<String> wanted, Set<String> found, boolean description) {
        for (String spec : wanted) {
            if (found.contains(spec)) continue;
            String prefix = prefix(spec);
            // Bare numbers in prose can also be dates or quantities.
            if (description && prefix.isEmpty()) continue;
            if (found.stream().anyMatch(value -> prefix(value).equals(prefix))) return true;
        }
        return false;
    }

    private static String productClass(String code) {
        String digits = code.replaceAll("\\D", "");
        return digits.substring(0, Math.min(4, digits.length()));
    }

    private static String prefix(String spec) {
        int i = 0;
        while (i < spec.length() && Character.isLetter(spec.charAt(i))) i++;
        return spec.substring(0, i);
    }

    private double energy(Set<String> words) {
        double sum = 0;
        for (var word : words) {
            double weight = weights.getOrDefault(word, 1 + Math.log(1d + documents.size()));
            sum += weight * weight;
        }
        return sum;
    }

    private static Terms terms(String value) {
        Set<String> words = new HashSet<>(), specs = new HashSet<>();
        var matcher = TOKEN.matcher(value.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("['’‘ʻʼ\u0060]", ""));
        while (matcher.find()) {
            String token = matcher.group().replace(',', '.');
            if (Character.isDigit(token.charAt(token.length() - 1))) {
                specs.add(token.replace('а','a').replace('м','m').replace('х','x'));
            }
            else if (token.length() >= 3 && !STOP.contains(token)) words.add(ALIASES.getOrDefault(token, ALIASES.getOrDefault(stem(token), stem(token))));
        }
        return new Terms(words, specs);
    }

    /** Drops a grammatical ending, so "насосы" and "насос" are one word. */
    private static String stem(String word) {
        String stem = ENDING.matcher(word).replaceFirst("");
        return stem.length() >= 4 ? stem : word;
    }

    private static Map<String, String> aliases() {
        Map<String, String> result = new HashMap<>();
        for (String group : List.of("бумага бумаги qogoz қоғоз paper", "труба трубы труб quvur quvurlar pipe pipes",
                "кабель кабеля kabel cable", "цемент sement cement", "принтер принтера printer",
                "компьютер компьютерлар kompyuter computer", "стол stoli stol table", "стул stul chair",
                "офисная офисной ofis office", "стальной стальная стальные polat steel",
                "молоко sut milk", "вода воды suv water", "картон karton cardboard", "насос nasos pump",
                "кирпич кирпичи gisht ғишт brick", "керамический керамическая керамика keramik ceramic",
                "арматура armatura rebar", "краска boyoq бўёқ paint",
                "стекло shisha oyna glass", "дверь eshik door", "сахар shakar sugar",
                "мебель mebel furniture", "кресло kreslo armchair", "одежда kiyim clothing",
                "обувь poyabzal footwear", "ткань mato fabric", "металл metall metal",
                "дерево yogoch ёғоч wood", "пластик plastmassa plastic", "плитка kafel tile",
                "лампа chiroq lamp", "ноутбук noutbuk laptop", "масло yog ёғ oil",
                "хлеб non bread", "мясо gosht гўшт meat", "рыба baliq fish",
                "мыло sovun soap", "песок qum sand", "щебень shagal gravel",
                "бетон beton concrete", "проволока sim wire", "гвоздь mix nail", "болт bolt")) {
            String[] tokens = group.split(" ");
            for (String token : tokens) result.put(token, stem(tokens[0]));
        }
        return result;
    }
}
