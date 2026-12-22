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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

@Component
public class SellerDirectories {
    public record Company(String name, String tin, String phone, String status) { }
    public record Companies(boolean enabled, List<Company> items) { }

    private static final String ORGINFO = "https://developers.orginfo.uz/v1/organizations";
    private static final String SOLIQ = "https://tasnif.soliq.uz/api/cls-api/elasticsearch/search";
    private static final String ICPPA = "https://tasnif-adapter.icppa.uz/";
    private final String orginfoKey;
    private final ObjectMapper json;
    private final Semaphore connections = new Semaphore(6);
    private final Cache<String, List<CodeOption>> soliq = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(30)).maximumSize(1000).build();

    public SellerDirectories(@Value("${ORGINFO_API_KEY:}") String orginfoKey, ObjectMapper json) {
        this.orginfoKey = orginfoKey.strip();
        this.json = json;
    }

    public Companies companies(String query, String lang) throws IOException {
        if (orginfoKey.isEmpty()) return new Companies(false, List.of());
        boolean tin = query.matches("[0-9]{9}");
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
                    entry.path("status").asText("")));
            if (result.size() == 5) break;
        }
        return new Companies(true, result);
    }

    public List<CodeOption> mxik(String query, boolean uzbek) throws IOException {
        String url = SOLIQ + "?size=6&page=0&lang=" + (uzbek ? "uz_latn" : "ru") + "&search=" + encode(query);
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
            if (codes.size() == 6) break;
        }
        List<CodeOption> result = List.copyOf(codes.values());
        soliq.put(url, result);
        return result;
    }

    public List<CodeOption> related(String field, String code, String lang) throws IOException {
        if (!CodeOption.valid(field, code)) throw new IllegalArgumentException("Invalid code");
        String locale = lang.equals("uz") ? "uz" : "ru";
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
