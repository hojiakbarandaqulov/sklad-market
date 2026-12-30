package org.example.ai.autofill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;

@Component
public class SellerDirectories {
    public record Company(String name, String tin, String phone, String status, String address) { }
    public record Companies(boolean enabled, List<Company> items) { }

    private static final String ORGINFO = "https://developers.orginfo.uz/v1/organizations";
    private static final String SOLIQ = "https://tasnif.soliq.uz/api/cls-api/elasticsearch/search";
    private static final int SOLIQ_PAGE = 200;
    private static final String ICPPA = "https://tasnif-adapter.icppa.uz/";
    private static final String ICPPA_SEARCH = ICPPA + "api/v1/text-search/search";
    private static final String ICPPA_ENKT = ICPPA + "api/v1/registries/enkt/search";
    private static final String ORGINFO_PUBLIC = "https://orginfo.uz/";
    private final String orginfoKey;
    private final ObjectMapper json;
    private final boolean orginfoPublic;
    private volatile long publicPausedUntil = System.nanoTime();
    private volatile long icppaRegistryPausedUntil = System.nanoTime();
    private final Semaphore connections = new Semaphore(12);
    // The description search takes 2-3 seconds. Keep it from starving the quick lookups.
    private final Semaphore searches = new Semaphore(6);
    private final Cache<String, Companies> companies = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(6)).maximumSize(2000).build();
    private final Cache<String, List<CodeOption>> soliq = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(30)).maximumSize(100).build();
    private final Cache<String, List<CodeOption>> enktNamesCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(6)).maximumSize(2000).build();
    private final Cache<String, String> enktRussianTwins = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(12)).maximumSize(4000).build();

    public SellerDirectories(@Value("${ORGINFO_API_KEY:}") String orginfoKey,
                             @Value("${ai.directories.orginfo-public:true}") boolean orginfoPublic, ObjectMapper json) {
        this.orginfoKey = orginfoKey.strip();
        this.orginfoPublic = orginfoPublic;
        this.json = json;
    }

    /** Search-as-you-type uses the free public page. The paid API is reserved for one exact tax ID. */
    public Companies companies(String query, String lang) throws IOException {
        boolean tin = query.matches("[0-9]{9}");
        boolean paid = !orginfoKey.isEmpty() && (tin || !orginfoPublic);
        if (!paid && !orginfoPublic) return new Companies(false, List.of());
        String key = lang + ":" + query.toLowerCase(Locale.ROOT);
        Companies cached = companies.getIfPresent(key);
        if (cached != null) return cached;
        Companies result;
        try {
            result = paid ? registered(query, tin, lang) : published(query, tin, lang);
        } catch (IOException failure) {
            if (!paid || !orginfoPublic) throw failure;
            result = published(query, tin, lang);
        }
        companies.put(key, result);
        return result;
    }

    private Companies published(String query, boolean tin, String lang) throws IOException {
        if (System.nanoTime() - publicPausedUntil < 0) throw new IOException();
        var response = fetch(ORGINFO_PUBLIC + (lang.equals("uz") ? "uz" : lang.equals("en") ? "en" : "ru")
                + "/search/organizations/?q=" + encode(query) + "&sort=active", false);
        // The site limits requests by address; asking again at once only prolongs the block.
        if (response.statusCode() == 429) publicPausedUntil = System.nanoTime() + 60_000_000_000L;
        if (response.statusCode() != 200) throw new IOException();
        return new Companies(true, publishedCompanies(response.parse(), query, tin));
    }

    // Founder and manager cards show a person's or parent's name next to another company's INN.
    static List<Company> publishedCompanies(Document page, String query, boolean tin) {
        List<Company> found = new ArrayList<>();
        for (Element card : page.select("a.og-card[href*=/organization/]")) {
            if (card.selectFirst("img[src*=location]") == null) continue;
            var labels = card.select("span").eachText();
            String id = labels.isEmpty() ? "" : labels.getFirst().strip();
            Element title = card.selectFirst(".card-title");
            String name = title == null ? "" : title.text().strip();
            if (!id.matches("[0-9]{9}") || (tin && !id.equals(query)) || name.isBlank() || name.length() > 120) continue;
            Element status = card.selectFirst("span.text-danger"), address = card.selectFirst(".card-body p");
            String place = address == null ? "" : address.text().strip();
            found.add(new Company(name, id, null, status == null ? "" : status.text().strip(),
                    place.substring(0, Math.min(place.length(), 160))));
        }
        found.sort(Comparator.comparing(company -> !company.status().isEmpty()));
        return List.copyOf(found.subList(0, Math.min(found.size(), 8)));
    }

    private Companies registered(String query, boolean tin, String lang) throws IOException {
        String url = tin ? ORGINFO + "/" + query : ORGINFO + "?q=" + encode(query) + "&page_size=5";
        Connection.Response response = fetch(url, true);
        if (tin && response.statusCode() == 404) return new Companies(true, List.of());
        JsonNode root = parseJson(response);
        if (!tin && !root.path("items").isArray()) throw new IOException();
        List<Company> result = new ArrayList<>();
        Iterable<JsonNode> items = tin ? List.of(root) : root.path("items");
        for (JsonNode entry : items) {
            String id = entry.path("tin").asText("");
            if (!id.matches("[0-9]{9}") || (tin && !id.equals(query))) continue;
            JsonNode names = entry.path("name");
            String name = names.path(lang).asText("");
            if (name.isBlank()) name = names.path("ru").asText("");
            if (name.isBlank()) name = names.path("uz").asText("");
            if (name.isBlank() || name.length() > 120) continue;
            String phone = entry.path("phone").asText("");
            result.add(new Company(name, id, phone.matches("\\+?[0-9 ()-]{9,31}") ? phone : null,
                    entry.path("status").asText(""), entry.path("address").asText("")));
            if (result.size() == 5) break;
        }
        return new Companies(true, result);
    }

    /**
     * All four codes for a product description, best first. ICPPA ranks the candidates and returns MXIK
     * as an 11-digit group, which Soliq expands to the 17 digits an invoice needs.
     */
    public List<CodeOption> suggest(String query, boolean uzbek) throws IOException {
        JsonNode root = describe(query, uzbek);
        List<CodeOption> result = new ArrayList<>();
        for (String field : List.of("enkt", "tnved", "skp")) {
            for (JsonNode entry : root.path(field).path("codes")) add(result, field, entry);
        }
        int groups = 0;
        for (JsonNode entry : root.path("ikpu").path("codes")) {
            String group = entry.path("code").asText("");
            if (CodeOption.valid("mxik", group)) add(result, "mxik", entry);
            if (!group.matches("[0-9]{11}") || ++groups > 2) continue;
            // Cement has 170 codes, one for each producer and grade, so the closest group is listed in full.
            int limit = groups == 1 ? SOLIQ_PAGE : 20;
            try {
                mxik(group, uzbek).stream().filter(item -> item.code().startsWith(group))
                        .sorted(Comparator.comparing(item -> !item.code().endsWith("000000"))).limit(limit).forEach(result::add);
            } catch (IOException unavailable) {
                // Three ready codes are still useful. The empty field can be filled by hand.
                if (result.isEmpty()) throw unavailable;
            }
        }
        return List.copyOf(result);
    }

    private static void add(List<CodeOption> result, String field, JsonNode entry) {
        String code = entry.path("code").asText(""), name = entry.path("name").asText("");
        if (CodeOption.valid(field, code) && !name.isBlank())
            result.add(new CodeOption(field, code, name.substring(0, Math.min(name.length(), 260)), "ICPPA", null));
    }

    JsonNode describe(String query, boolean uzbek) throws IOException {
        if (!searches.tryAcquire()) throw new IOException();
        try {
            var response = Jsoup.connect(ICPPA_SEARCH).timeout(9000).maxBodySize(1024 * 1024)
                    .userAgent("SkladMarket/1.0").ignoreContentType(true).ignoreHttpErrors(true).followRedirects(false)
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .requestBody(json.writeValueAsString(Map.of("text", query, "ui_lang", uzbek ? "oz" : "ru")))
                    .method(Connection.Method.POST).execute();
            buffer(response);
            return parseJson(response);
        } finally {
            searches.release();
        }
    }

    /** Soliq matches any fragment ("А4" finds chocolate), so keep only names that share a real word. */
    public List<CodeOption> mxikByName(String query, boolean uzbek) throws IOException {
        List<String> words = SearchWords.of(query);
        if (words.isEmpty()) return List.of();
        return mxik(String.join(" ", words), uzbek).stream()
                .filter(item -> SearchWords.anySimilar(words, item.name())).limit(20).toList();
    }

    List<CodeOption> mxik(String query, boolean uzbek) throws IOException {
        String url = SOLIQ + "?size=" + SOLIQ_PAGE + "&page=0&lang=" + (uzbek ? "uz_latn" : "ru") + "&search=" + encode(query);
        List<CodeOption> cached = soliq.getIfPresent(url);
        if (cached != null) return cached;
        JsonNode root = parseJson(fetch(url, false));
        if (!root.path("success").asBoolean() || !root.path("data").isArray()) throw new IOException();
        Map<String, CodeOption> codes = new LinkedHashMap<>();
        for (JsonNode entry : root.path("data")) {
            String code = entry.path("mxikCode").asText("");
            String name = entry.path("name").asText("");
            if (CodeOption.valid("mxik", code) && !name.isBlank() && name.length() <= 500) {
                codes.put(code, new CodeOption("mxik", code, name, "Tasnif Soliq",
                        entry.path("recommendedUnitsName").asText(null)));
            }
        }
        List<CodeOption> result = List.copyOf(codes.values());
        soliq.put(url, result);
        return result;
    }

    /** Official Uzbek Latin ENKT names from ICPPA's public registry, cached and fail-open. */
    public List<CodeOption> enktNames(String query) {
        String norm = SearchWords.normalize(query);
        if (norm.length() < 4) return List.of();
        List<CodeOption> cached = enktNamesCache.getIfPresent(norm);
        if (cached != null) return cached;
        if (System.nanoTime() - icppaRegistryPausedUntil < 0) return List.of();
        try {
            var response = fetch(ICPPA_ENKT + "?q=" + encode(query), false);
            if (response.statusCode() == 429) {
                icppaRegistryPausedUntil = System.nanoTime() + 60_000_000_000L;
                return List.of();
            }
            JsonNode root = parseJson(response);
            List<CodeOption> result = parseUzbekEnktNames(root, norm);
            enktNamesCache.put(norm, result);
            return result;
        } catch (IOException unavailable) {
            return List.of();
        }
    }

    public Optional<String> russianTwin(String uzbek) {
        String direct = enktRussianTwins.getIfPresent(SearchWords.normalize(uzbek));
        if (direct != null) return Optional.of(direct);
        return Optional.ofNullable(enktRussianTwins.getIfPresent(SearchWords.fold(uzbek)));
    }

    private List<CodeOption> parseUzbekEnktNames(JsonNode root, String normQuery) {
        if (!root.path("items").isArray()) return List.of();
        String foldedQuery = SearchWords.foldNormalized(normQuery);
        String[] qWords = foldedQuery.split(" ");
        Map<String, CodeOption> unique = new LinkedHashMap<>();
        for (JsonNode entry : root.path("items")) {
            if (!entry.path("leaf").asBoolean()) continue;
            String code = entry.path("code").asText("");
            if (!CodeOption.valid("enkt", code)) continue;
            String oz = cleanSpaces(entry.path("names").path("oz").asText(""));
            if (oz.isBlank() || oz.length() > 120) continue;
            String foldedOz = SearchWords.fold(oz);
            if (!allWordsMatch(qWords, foldedOz.split(" "))) continue;
            String ru = cleanSpaces(entry.path("names").path("ru").asText(""));
            String normOz = SearchWords.normalize(oz);
            if (!ru.isBlank() && !normOz.isEmpty()) {
                enktRussianTwins.put(normOz, ru);
                enktRussianTwins.put(foldedOz, ru);
            }
            unique.putIfAbsent(normOz, new CodeOption("enkt", code, oz, "ICPPA", null));
        }
        return unique.values().stream()
                .sorted(Comparator
                        .comparing((CodeOption o) -> !SearchWords.fold(o.name()).equals(foldedQuery))
                        .thenComparing(o -> {
                            String folded = SearchWords.fold(o.name());
                            return !folded.startsWith(foldedQuery) && !folded.endsWith(foldedQuery);
                        })
                        .thenComparingInt(o -> o.name().split(" ").length)
                        .thenComparingInt(o -> o.name().length())
                        .thenComparing(CodeOption::code))
                .limit(8).toList();
    }

    private static boolean allWordsMatch(String[] qWords, String[] targetWords) {
        for (String qw : qWords) {
            boolean matched = false;
            for (String tw : targetWords) {
                if (tw.startsWith(qw) || (qw.length() > 4 && SearchWords.similar(qw, tw))
                        || (qw.length() >= 5 && tw.endsWith(qw) && tw.length() - qw.length() >= 3)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return true;
    }

    private static String cleanSpaces(String value) {
        return value.replace('\u00A0', ' ').replaceAll("\\s+", " ").strip();
    }

    public List<CodeOption> related(String field, String code, String lang) throws IOException {
        if (!CodeOption.valid(field, code)) throw new IllegalArgumentException("Invalid code");
        String locale = lang.equals("uz") ? "uz" : "ru"; // Web route /uz is Uzbek Latin; /oz is Uzbek Cyrillic.
        var response = fetch(ICPPA + locale + "?code=" + code + "&type=" + field, false);
        if (response.statusCode() != 200) throw new IOException();
        return relatedOptions(response.parse(), code);
    }

    // Use only links in visible results for this exact anchor. Never follow remote links.
    static List<CodeOption> relatedOptions(Document doc, String code) throws IOException {
        Element anchor = doc.selectFirst("[data-testid=anchor] #anchor-code");
        if (anchor == null || !anchor.text().replace(" ", "").equals(code)) throw new IOException();
        Map<String, CodeOption> options = new LinkedHashMap<>();
        for (Element link : doc.select("[data-testid^=block-] li a[href]")) {
            String href = link.attr("href");
            int start = href.indexOf("?code=") + 6;
            int end = href.indexOf("&type=", start);
            if (start < 6 || end < 0) continue;
            String value = href.substring(start, end);
            String field = href.substring(end + 6);
            if (!CodeOption.valid(field, value) || value.equals(code)) continue;
            var spans = link.closest("li").select("> span");
            String title = spans.isEmpty() ? "" : spans.last().text();
            if (title.isBlank()) continue;
            options.putIfAbsent(value, new CodeOption(field, value,
                    title.substring(0, Math.min(title.length(), 260)), "ICPPA", null));
            if (options.size() >= 60) break;
        }
        return List.copyOf(options.values());
    }

    Connection.Response fetch(String url, boolean paid) throws IOException {
        if (!connections.tryAcquire()) throw new IOException();
        try {
            Connection request = Jsoup.connect(url).timeout(2000).maxBodySize(1024 * 1024)
                    .userAgent("SkladMarket/1.0").ignoreContentType(true).ignoreHttpErrors(true)
                    .followRedirects(false);
            if (paid) request.header("Authorization", "Bearer " + orginfoKey);
            Connection.Response response = request.execute();
            buffer(response);
            return response;
        } finally {
            connections.release();
        }
    }

    // jsoup may defer a read timeout until the body is consumed. Treat it as a provider
    // failure so the same fallback/retry policy applies to headers and bodies.
    static void buffer(Connection.Response response) throws IOException {
        try {
            response.bodyAsBytes();
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
    }

    private JsonNode parseJson(Connection.Response response) throws IOException {
        if (response.statusCode() != 200) throw new IOException();
        JsonNode root = json.readTree(response.bodyAsBytes());
        if (root == null || !root.isObject()) throw new IOException();
        return root;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
