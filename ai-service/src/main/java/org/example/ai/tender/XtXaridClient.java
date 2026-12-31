package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ai.autofill.CodeOption;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;

/** Public XT-Xarid (Hayot Birja) procurement feeds via its open JSON-RPC endpoint. */
@Component
class XtXaridClient implements TenderSource {
    static final int KIND = 5;
    static final long BASE_ID = 500_000_000_000L;

    private static final String RPC = "https://api.xt-xarid.uz/rpc";
    private static final int MAX_BODY = 6 * 1024 * 1024;
    private static final int PAGE_SIZE = 50;
    private static final int MAX_PAGES = 10;
    private static final Set<String> OPEN_STATUSES = Set.of("open", "publicated", "published", "accept_proposals");
    private static final List<String> REGISTRIES = List.of(
            "ref_tender_public",
            "ref_selection_public",
            "ref_reduction_object_public",
            "ref_request_proposals_public",
            "ref_comm_request_proposals_public");

    private final ObjectMapper json;

    XtXaridClient(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public List<Integer> kinds() {
        return List.of(KIND);
    }

    @Override
    public boolean completeOnScan(int kind) {
        return true;
    }

    JsonNode rpc(String ref, int limit, int offset) throws IOException {
        Map<String, Object> params = Map.of("ref", ref, "op", "read", "limit", limit, "offset", offset, "filters", Map.of());
        String body = json.writeValueAsString(Map.of("id", 1, "jsonrpc", "2.0", "method", "ref", "params", params));
        var req = Jsoup.connect(RPC).timeout(15000).maxBodySize(MAX_BODY + 1)
                .userAgent("SkladMarket/1.0").ignoreContentType(true).followRedirects(false)
                .header("Accept", "application/json").header("Content-Type", "application/json")
                .header("Origin", "https://xt-xarid.uz").header("Referer", "https://xt-xarid.uz/")
                .method(Connection.Method.POST).requestBody(body);
        try {
            var response = req.execute();
            if (response.statusCode() != 200) throw new IOException("XT-Xarid unavailable: " + response.statusCode());
            byte[] bytes = response.bodyAsBytes();
            if (bytes.length > MAX_BODY) throw new IOException("Oversized XT-Xarid response");
            return json.readTree(bytes);
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    @Override
    public List<TenderLot> scan(int kind) throws IOException {
        Map<Long, TenderLot> lots = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        int succeeded = 0;
        IOException lastError = null;
        for (String registry : REGISTRIES) {
            try {
                scanRegistry(registry, now, lots);
                succeeded++;
            } catch (IOException ex) {
                lastError = ex;
            }
        }
        if (succeeded == 0 && lastError != null) throw lastError;
        return List.copyOf(lots.values());
    }

    private void scanRegistry(String registry, long now, Map<Long, TenderLot> target) throws IOException {
        boolean commercial = "ref_comm_request_proposals_public".equals(registry);
        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode rows = rpc(registry, PAGE_SIZE, page * PAGE_SIZE).path("result");
            if (!rows.isArray()) throw new IOException("Invalid XT-Xarid response for " + registry);
            if (rows.isEmpty()) break;
            int activeOnPage = 0;
            for (JsonNode row : rows) {
                TenderLot lot = commercial ? parseCommercial(row, now) : parseProcedure(row, now);
                if (lot != null) {
                    target.putIfAbsent(lot.id(), lot);
                    activeOnPage++;
                }
            }
            if (rows.size() < PAGE_SIZE || activeOnPage == 0) break;
        }
    }

    private TenderLot parseProcedure(JsonNode row, long now) {
        long rawId = row.path("id").asLong();
        if (rawId <= 0 || rawId > MAX_RAW_ID) return null;
        String status = row.path("status").asText("").toLowerCase(Locale.ROOT);
        long remain = row.path("remain_time").asLong(0);
        if (remain <= 0 || (!status.isEmpty() && !OPEN_STATUSES.contains(status))) return null;
        long deadline = resolveDeadline(row, now, remain);
        if (deadline <= now) return null;

        JsonNode meta = row.path("meta");
        List<TenderLot.Line> lines = parseGoodMaps(meta.path("good_maps"));
        String number = firstNonBlank(TenderSource.text(row, "contract_num", 40), String.valueOf(rawId));
        String title = chooseTitle(TenderSource.text(row, "name", 500), lines, number);
        String buyer = firstNonBlank(TenderSource.text(row, "company_name", 240),
                TenderSource.text(meta, "company_name", 240));
        String region = extractRegion(meta.path("area_path"));
        String cost = firstNonBlank(TenderSource.numberText(row, "totalcost"),
                firstNonBlank(TenderSource.numberText(row, "start_price"), TenderSource.numberText(row, "price")));
        String currency = TenderSource.normalizeCurrency(row.path("currency").asText("UZS"));
        long id = TenderSource.namespacedId(BASE_ID, rawId);
        return new TenderLot(id, KIND, number, title, buyer, region, cost, currency, deadline, "",
                lines, TenderLot.SOURCE_XT_XARID, "https://xt-xarid.uz/procedure/" + rawId + "/core");
    }

    private TenderLot parseCommercial(JsonNode row, long now) {
        long rawId = row.path("id").asLong();
        if (rawId <= 0 || rawId > MAX_RAW_ID) return null;
        String status = row.path("status").asText("").toLowerCase(Locale.ROOT);
        if (!OPEN_STATUSES.contains(status)) return null;
        long deadline = TenderSource.parseDeadline(firstNonBlank(
                row.path("receipt_close_at").asText(""), row.path("close_at").asText("")));
        if (deadline <= now) return null;

        JsonNode product = row.path("product");
        String code = firstNonBlank(TenderSource.text(row, "product_code", 32),
                TenderSource.text(product, "product_id", 32)).replace('_', '-');
        Map<String, String> codes = new HashMap<>();
        if (CodeOption.valid("enkt", code)) codes.put("enkt", code);
        String name = TenderSource.text(product, "product_name", 240);
        String category = TenderSource.text(product.path("category"), "title", 160);
        String desc = TenderSource.text(row, "desc", 600);
        String unit = TenderSource.text(row, "unit", 32);
        List<TenderLot.Line> lines = name.isEmpty() && codes.isEmpty() ? List.of()
                : List.of(new TenderLot.Line(name, category, desc, unit, codes));
        String number = String.valueOf(rawId);
        String title = firstNonBlank(name, "XT-Xarid B2B № " + number);
        String buyer = TenderSource.text(row, "company_name", 240);
        String cost = TenderSource.numberText(row, "price");
        String currency = TenderSource.normalizeCurrency(row.path("currency").asText("UZS"));
        long id = TenderSource.namespacedId(BASE_ID, rawId);
        return new TenderLot(id, KIND, number, title, buyer, "", cost, currency, deadline, desc,
                lines, TenderLot.SOURCE_XT_XARID, "https://xt-xarid.uz/business_request_proposals");
    }

    private static List<TenderLot.Line> parseGoodMaps(JsonNode items) {
        if (!items.isArray()) return List.of();
        List<TenderLot.Line> lines = new ArrayList<>();
        for (JsonNode item : items) {
            String code = TenderSource.text(item, "id", 32).replace('_', '-');
            Map<String, String> codes = new HashMap<>();
            if (CodeOption.valid("enkt", code)) codes.put("enkt", code);
            JsonNode tr = item.path("translate_name");
            String ru = firstNonBlank(TenderSource.text(tr, "ru-RU", 240), TenderSource.text(item, "name", 240));
            String uz = TenderSource.text(tr, "uz-UZ@latin", 240);
            String primary = firstNonBlank(ru, uz);
            String alt = (!uz.isEmpty() && !uz.equalsIgnoreCase(primary)) ? uz : "";
            JsonNode catNode = item.path("category");
            String category = firstNonBlank(TenderSource.text(catNode, "title", 160),
                    TenderSource.text(catNode.path("name"), "uz-UZ@latin", 160));
            String desc = TenderSource.text(item, "desc", 600);
            String amount = TenderSource.numberText(item, "amount");
            String unit = TenderSource.text(item, "unit", 32);
            String quantity = unit.isEmpty() ? amount : (amount.isEmpty() ? unit : amount + " " + unit);
            if (!primary.isEmpty() || !codes.isEmpty()) {
                lines.add(new TenderLot.Line(primary, category, desc, quantity, codes, alt));
            }
        }
        return lines;
    }

    private static long resolveDeadline(JsonNode row, long now, long remainSeconds) {
        // Prefer deterministic timestamps so unchanged lots do not churn JSONB on every scan.
        for (String field : List.of("close_at", "agree_at")) {
            String raw = row.path(field).asText("").strip();
            if (raw.contains("T")) {
                long parsed = TenderSource.parseDeadline(raw);
                if (parsed > now) return parsed;
            }
        }
        long dateOnly = TenderSource.parseDeadline(row.path("close_at").asText(""));
        if (dateOnly > now) return dateOnly;
        return remainSeconds > 0 ? now + remainSeconds * 1000L : 0;
    }

    private static String extractRegion(JsonNode areaPath) {
        if (!areaPath.isArray()) return "";
        String fallback = "";
        for (JsonNode entry : areaPath) {
            String path = entry.path("path").asText("");
            String name = TenderSource.text(entry, "name", 120);
            if (name.isEmpty() || "area.33".equals(path)) continue;
            // Two-segment path like "area.33.2152" is the region/city level.
            if (path.matches("area\\.33\\.\\d+")) return name;
            if (fallback.isEmpty()) fallback = name;
        }
        return fallback;
    }

    private static String chooseTitle(String rawTitle, List<TenderLot.Line> lines, String number) {
        boolean generic = rawTitle.isBlank() || rawTitle.startsWith("ПГЗ из Агенства") || rawTitle.startsWith("ПГЗ из Агентства");
        if (!generic) return rawTitle;
        if (!lines.isEmpty() && !lines.getFirst().name().isBlank()) {
            String first = lines.getFirst().name();
            return lines.size() == 1 ? first : TenderSource.clip(first + " (+" + (lines.size() - 1) + ")", 500);
        }
        return rawTitle.isBlank() ? ("XT-Xarid № " + number) : rawTitle;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b == null ? "" : b);
    }
}
