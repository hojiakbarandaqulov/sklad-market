package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ai.autofill.CodeOption;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

@Component
class UzexClient implements TenderSource {
    private static final String API = "https://apietender.uzex.uz/api/common/";
    private static final int MAX_BODY = 4 * 1024 * 1024;
    private final ObjectMapper json;

    UzexClient(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public List<Integer> kinds() {
        return List.of(1, 2);
    }

    @Override
    public TenderLot details(int kind, TenderLot lot) throws IOException, InterruptedException {
        return details(lot);
    }

    JsonNode request(String path, String body) throws IOException {
        // Bound the body read too, including a server that stalls after sending headers.
        var request = Jsoup.connect(API + path).timeout(12000).maxBodySize(MAX_BODY + 1)
                .userAgent("SkladMarket/1.0").ignoreContentType(true).followRedirects(false)
                .header("Language", "ru").header("Accept", "application/json");
        if (body != null) request.header("Content-Type", "application/json").method(Connection.Method.POST).requestBody(body);
        try {
            var response = request.execute();
            if (response.statusCode() != 200) throw new IOException("UZEX unavailable");
            byte[] bytes = response.bodyAsBytes();
            if (bytes.length > MAX_BODY) throw new IOException("Oversized UZEX response");
            return json.readTree(bytes);
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    // Both feeds sort by deadline. Reconcile a complete scan only, never a partial page.
    @Override
    public List<TenderLot> scan(int type) throws IOException, InterruptedException {
        Map<Long, TenderLot> lots = new LinkedHashMap<>();
        int total = -1;
        for (int from = 1; total < 0 || from <= total; from += 100) {
            var rows = request("TradeList", json.writeValueAsString(Map.of(
                    "From", from, "To", from + 99, "TypeId", type, "System_Id", 0)));
            if (!rows.isArray() || rows.isEmpty() || rows.size() > 100) throw new IOException("Empty listing");
            if (total < 0) total = rows.get(0).path("total_count").asInt();
            if (total > 10000 || rows.size() != Math.min(100, total - from + 1)) throw new IOException("Incomplete listing");
            for (var row : rows) {
                long id = row.path("id").asLong();
                if (id <= 0 || row.path("rn").asInt() != lots.size() + 1 || lots.containsKey(id)
                        || row.path("total_count").asInt() != total || row.path("type_id").asInt() != type)
                    throw new IOException("Listing changed during scan");
                lots.put(id, new TenderLot(id, type, text(row, "display_no", 40), text(row, "name", 500),
                        text(row, "seller_name", 240), text(row, "region_name", 120),
                        text(row, "cost", 36), text(row, "currency_codeabc", 8), deadline(row), "", List.of()));
            }
        }
        return List.copyOf(lots.values());
    }

    TenderLot details(TenderLot lot) throws IOException, InterruptedException {
        var data = request("GetTrade/" + lot.id() + "/0", null);
        if (data.path("id").asLong() != lot.id() || !data.hasNonNull("status_id")) throw new IOException("Bad lot");
        if (data.path("status_id").asInt() != 4) return null;
        JsonNode rows = array(data.path("budget_products"));
        if (rows.isEmpty()) rows = array(data.path("products"));
        List<TenderLot.Line> lines = new ArrayList<>();
        for (var item : rows) {
            String code = text(item, "Product_Code", 32);
            var codes = new HashMap<String, String>();
            // Product_Code is ENKT. A similarly formatted value is not another classifier.
            if (CodeOption.valid("enkt", code)) codes.put("enkt", code);
            lines.add(new TenderLot.Line(text(item, "Product_Name", 240), text(item, "Category_Name", 160),
                    text(item, "Description", 600), text(item, "Quantity", 48), codes));
        }
        return new TenderLot(lot.id(), lot.type(), lot.number(), lot.title(), lot.buyer(), lot.region(),
                lot.cost(), lot.currency(), deadline(data), text(data, "description", 800), lines);
    }

    private JsonNode array(JsonNode node) throws IOException {
        if (node.isTextual() && !node.asText().isBlank()) node = json.readTree(node.asText());
        if (node.isMissingNode() || node.isNull() || node.asText().isBlank() && node.isTextual()) return json.createArrayNode();
        if (!node.isArray()) throw new IOException("Invalid lines");
        return node;
    }

    private static long deadline(JsonNode row) {
        return LocalDateTime.parse(row.path("end_date").asText()).atZone(ZoneId.of("Asia/Tashkent")).toInstant().toEpochMilli();
    }

    static String text(JsonNode row, String field, int limit) {
        String value = row.path(field).asText("").replace('\0', ' ').strip();
        return value.substring(0, Math.min(limit, value.length()));
    }
}
