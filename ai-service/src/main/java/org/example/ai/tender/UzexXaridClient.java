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

/** Public UZEX Xarid feeds beyond eTender: Price Requests (prequest) and National Auction (auctionx). */
@Component
class UzexXaridClient implements TenderSource {
    static final int KIND_PREQUEST = 3;
    static final int KIND_AUCTIONX = 4;
    static final long BASE_PREQUEST = 300_000_000_000L;
    static final long BASE_AUCTIONX = 400_000_000_000L;

    private static final String PREQUEST_API = "https://xarid-api-prequest.uzex.uz/api/Public/";
    private static final String AUCTIONX_API = "https://xarid-api-auctionx.uzex.uz/api/Lot/";
    private static final int MAX_BODY = 4 * 1024 * 1024;
    private static final int MAX_LOTS = 2000;
    private final ObjectMapper json;

    UzexXaridClient(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public List<Integer> kinds() {
        return List.of(KIND_PREQUEST, KIND_AUCTIONX);
    }

    JsonNode request(String url, String body) throws IOException {
        var req = Jsoup.connect(url).timeout(12000).maxBodySize(MAX_BODY + 1)
                .userAgent("SkladMarket/1.0").ignoreContentType(true).followRedirects(false)
                .header("Language", "ru").header("Accept", "application/json");
        if (body != null) req.header("Content-Type", "application/json").method(Connection.Method.POST).requestBody(body);
        try {
            var response = req.execute();
            if (response.statusCode() != 200) throw new IOException("UZEX Xarid unavailable: " + response.statusCode());
            byte[] bytes = response.bodyAsBytes();
            if (bytes.length > MAX_BODY) throw new IOException("Oversized UZEX Xarid response");
            return json.readTree(bytes);
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    @Override
    public List<TenderLot> scan(int kind) throws IOException {
        return switch (kind) {
            case KIND_PREQUEST -> scanPrequest();
            case KIND_AUCTIONX -> scanAuctionX();
            default -> throw new IllegalArgumentException("Unsupported UZEX Xarid kind: " + kind);
        };
    }

    private List<TenderLot> scanPrequest() throws IOException {
        Map<Long, TenderLot> lots = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        int total = -1;
        for (int from = 1; total < 0 || from <= Math.min(total, MAX_LOTS); from += 100) {
            JsonNode envelope = request(PREQUEST_API + "GetLots",
                    json.writeValueAsString(Map.of("From", from, "To", from + 99)));
            JsonNode rows = envelope.path("Data");
            if (!rows.isArray()) throw new IOException("Invalid prequest listing");
            if (rows.isEmpty()) break;
            if (total < 0) total = rows.get(0).path("totalCount").asInt(rows.size());
            for (JsonNode row : rows) {
                long rawId = row.path("id").asLong();
                if (rawId <= 0 || rawId > MAX_RAW_ID) continue;
                long deadline = TenderSource.parseDeadline(row.path("endDate").asText(""));
                if (deadline <= now) continue;
                long id = TenderSource.namespacedId(BASE_PREQUEST, rawId);
                String number = TenderSource.text(row, "displayId", 40);
                if (number.isEmpty()) number = String.valueOf(rawId);
                String category = TenderSource.text(row, "categoryName", 240);
                String buyer = TenderSource.text(row, "customerName", 240);
                String region = extractRegion(TenderSource.text(row, "address", 160));
                String title = category.isEmpty() ? ("Таклиф сўрови № " + number) : category;
                lots.put(id, new TenderLot(id, KIND_PREQUEST, number, title, buyer, region,
                        TenderSource.numberText(row, "startCost"),
                        TenderSource.normalizeCurrency(row.path("currencyName").asText("UZS")),
                        deadline, "", List.of(), TenderLot.SOURCE_UZEX_XARID,
                        "https://xarid.uzex.uz/request-proposal/detail/" + rawId));
            }
            if (rows.size() < 100) break;
        }
        return List.copyOf(lots.values());
    }

    private List<TenderLot> scanAuctionX() throws IOException {
        Map<Long, TenderLot> lots = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        int total = -1;
        for (int from = 1; total < 0 || from <= Math.min(total, MAX_LOTS); from += 100) {
            JsonNode envelope = request(AUCTIONX_API + "GetList",
                    json.writeValueAsString(Map.of("from", from, "to", from + 99)));
            JsonNode rows = envelope.path("Data");
            if (!rows.isArray()) throw new IOException("Invalid auctionx listing");
            if (rows.isEmpty()) break;
            if (total < 0) total = rows.get(0).path("totalCount").asInt(rows.size());
            for (JsonNode row : rows) {
                long rawId = row.path("id").asLong();
                if (rawId <= 0 || rawId > MAX_RAW_ID) continue;
                long deadline = TenderSource.parseDeadline(row.path("endDate").asText(""));
                if (deadline <= now) continue;
                long id = TenderSource.namespacedId(BASE_AUCTIONX, rawId);
                String number = TenderSource.text(row, "displayNo", 40);
                if (number.isEmpty()) number = String.valueOf(rawId);
                String category = TenderSource.text(row, "categoryName", 240);
                String buyer = TenderSource.text(row, "customerName", 240);
                String region = joinNonBlank(TenderSource.text(row, "regionName", 80),
                        TenderSource.text(row, "districtName", 80));
                String title = category.isEmpty() ? ("Аукцион № " + number) : category;
                lots.put(id, new TenderLot(id, KIND_AUCTIONX, number, title, buyer, region,
                        TenderSource.numberText(row, "startCost"), "UZS", deadline, "", List.of(),
                        TenderLot.SOURCE_UZEX_XARID, "https://xarid.uzex.uz/new-auction/detail/" + rawId));
            }
            if (rows.size() < 100) break;
        }
        return List.copyOf(lots.values());
    }

    @Override
    public TenderLot details(int kind, TenderLot lot) throws IOException {
        return switch (kind) {
            case KIND_PREQUEST -> prequestDetails(lot);
            case KIND_AUCTIONX -> auctionXDetails(lot);
            default -> lot;
        };
    }

    private TenderLot prequestDetails(TenderLot lot) throws IOException {
        long rawId = lot.id() - BASE_PREQUEST;
        JsonNode data = request(PREQUEST_API + "GetLot?id=" + rawId, null).path("Data");
        if (data.path("id").asLong() != rawId) throw new IOException("Bad prequest lot");
        if (data.path("statusId").asInt() != 2) return null;
        long deadline = TenderSource.parseDeadline(data.path("endDate").asText(""));
        if (deadline <= 0) deadline = lot.deadline();
        List<TenderLot.Line> lines = parseDetails(data.path("details"), TenderSource.text(data, "categoryName", 160));
        String title = chooseTitle(lines, lot.title());
        String buyer = firstNonBlank(TenderSource.text(data, "customerName", 240), lot.buyer());
        String region = firstNonBlank(extractRegion(TenderSource.text(data, "deliveryAddress", 160)), lot.region());
        return new TenderLot(lot.id(), lot.type(), lot.number(), title, buyer, region,
                firstNonBlank(TenderSource.numberText(data, "startCost"), lot.cost()),
                TenderSource.normalizeCurrency(data.path("currencyName").asText(lot.currency())),
                deadline, TenderSource.text(data, "decreeName", 400), lines, lot.source(), lot.url());
    }

    private TenderLot auctionXDetails(TenderLot lot) throws IOException {
        long rawId = lot.id() - BASE_AUCTIONX;
        JsonNode data = request(AUCTIONX_API + "Get?id=" + rawId, null).path("Data");
        if (data.path("id").asLong() != rawId) throw new IOException("Bad auctionx lot");
        if (data.path("statusId").asInt() != 5) return null;
        long deadline = TenderSource.parseDeadline(data.path("endDate").asText(""));
        if (deadline <= 0) deadline = lot.deadline();
        List<TenderLot.Line> lines = parseDetails(data.path("details"), TenderSource.text(data, "categoryName", 160));
        String title = chooseTitle(lines, lot.title());
        String buyer = firstNonBlank(TenderSource.text(data, "customerName", 240), lot.buyer());
        String region = firstNonBlank(joinNonBlank(TenderSource.text(data, "regionName", 80),
                TenderSource.text(data, "districtName", 80)), lot.region());
        // Never copy phone/email/files from upstream payload.
        return new TenderLot(lot.id(), lot.type(), lot.number(), title, buyer, region,
                firstNonBlank(TenderSource.numberText(data, "startCost"), lot.cost()),
                lot.currency(), deadline, TenderSource.text(data, "description", 800), lines,
                lot.source(), lot.url());
    }

    private static List<TenderLot.Line> parseDetails(JsonNode rows, String fallbackCategory) {
        if (!rows.isArray()) return List.of();
        List<TenderLot.Line> lines = new ArrayList<>();
        for (JsonNode item : rows) {
            String code = TenderSource.text(item, "productCode", 32).replace('_', '-');
            Map<String, String> codes = new HashMap<>();
            if (CodeOption.valid("enkt", code)) codes.put("enkt", code);
            String name = TenderSource.text(item, "productName", 240);
            String category = firstNonBlank(TenderSource.text(item, "categoryName", 160), fallbackCategory);
            String desc = TenderSource.text(item, "description", 600);
            String qty = TenderSource.numberText(item, "quantity");
            String unit = TenderSource.text(item, "measureName", 32);
            String quantity = unit.isEmpty() ? qty : (qty.isEmpty() ? unit : qty + " " + unit);
            if (!name.isEmpty() || !codes.isEmpty()) {
                lines.add(new TenderLot.Line(name, category, desc, quantity, codes));
            }
        }
        return lines;
    }

    private static String chooseTitle(List<TenderLot.Line> lines, String fallback) {
        if (lines.isEmpty() || lines.getFirst().name().isBlank()) return fallback;
        String first = lines.getFirst().name();
        return lines.size() == 1 ? first : TenderSource.clip(first + " (+" + (lines.size() - 1) + ")", 500);
    }

    private static String extractRegion(String address) {
        if (address.isEmpty()) return "";
        int comma = address.indexOf(',');
        return TenderSource.clip(comma > 0 ? address.substring(0, comma) : address, 120);
    }

    private static String joinNonBlank(String a, String b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return TenderSource.clip(a + ", " + b, 120);
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b == null ? "" : b);
    }
}
