package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ai.autofill.CodeOption;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;

/** Public New Cooperation Portal feeds (auctions, tenders, selections, active e-shop & e-catalog trades). */
@Component
class CooperationClient implements TenderSource {
    static final int KIND_PROCEDURES = 6;
    static final int KIND_SHOP_TRADES = 7;

    static final long BASE_AUCTION = 600_000_000_000L;
    static final long BASE_LOCAL_AUCTION = 610_000_000_000L;
    static final long BASE_TENDER = 620_000_000_000L;
    static final long BASE_SELECTION = 630_000_000_000L;

    static final long BASE_ESHOP = 700_000_000_000L;
    static final long BASE_LOCAL_SHOP = 710_000_000_000L;
    static final long BASE_ECATALOG = 720_000_000_000L;

    private static final String CABINET = "https://cabinet.cooperation.uz/api/";
    private static final String OCELOT_SHOP = "https://new.cooperation.uz/ocelot/api-shop/LotRequest/GetLotsInTrade";
    private static final int MAX_BODY = 6 * 1024 * 1024;
    private static final int MAX_PAGES = 10;

    private final ObjectMapper json;

    CooperationClient(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public List<Integer> kinds() {
        return List.of(KIND_PROCEDURES, KIND_SHOP_TRADES);
    }

    @Override
    public boolean completeOnScan(int kind) {
        return kind == KIND_SHOP_TRADES;
    }

    JsonNode get(String url) throws IOException {
        var req = Jsoup.connect(url).timeout(15000).maxBodySize(MAX_BODY + 1)
                .userAgent("SkladMarket/1.0").ignoreContentType(true).followRedirects(false)
                .header("Accept", "application/json").header("Accept-Language", "uz");
        try {
            var response = req.execute();
            if (response.statusCode() != 200) throw new IOException("Cooperation unavailable: " + response.statusCode());
            byte[] bytes = response.bodyAsBytes();
            if (bytes.length > MAX_BODY) throw new IOException("Oversized Cooperation response");
            return json.readTree(bytes);
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    @Override
    public List<TenderLot> scan(int kind) throws IOException {
        return switch (kind) {
            case KIND_PROCEDURES -> scanProcedures();
            case KIND_SHOP_TRADES -> scanShopTrades();
            default -> throw new IllegalArgumentException("Unsupported Cooperation kind: " + kind);
        };
    }

    private List<TenderLot> scanProcedures() throws IOException {
        Map<Long, TenderLot> lots = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        int succeeded = 0;
        IOException lastError = null;
        record Endpoint(String path, long base, String webPrefix) {}
        List<Endpoint> endpoints = List.of(
                new Endpoint("auction/public/lots", BASE_AUCTION, "https://new.cooperation.uz/auction/"),
                new Endpoint("local-auction/public/lots", BASE_LOCAL_AUCTION, "https://new.cooperation.uz/local-auction/"),
                new Endpoint("tender/public", BASE_TENDER, "https://new.cooperation.uz/tender/"),
                new Endpoint("selection/public", BASE_SELECTION, "https://new.cooperation.uz/selection/"));
        for (Endpoint ep : endpoints) {
            try {
                for (int page = 1; page <= MAX_PAGES; page++) {
                    JsonNode root = get(CABINET + ep.path + "?pageIndex=" + page + "&page=" + page + "&pageSize=50");
                    JsonNode rows = root.path("data");
                    if (!rows.isArray() || rows.isEmpty()) break;
                    for (JsonNode row : rows) {
                        TenderLot lot = parseProcedureListing(row, ep.base, ep.webPrefix, now);
                        if (lot != null) lots.putIfAbsent(lot.id(), lot);
                    }
                    JsonNode pag = root.path("pagination");
                    if (!pag.path("hasNext").asBoolean(false) && !pag.path("hasNextPage").asBoolean(false)) break;
                }
                succeeded++;
            } catch (IOException ex) {
                lastError = ex;
            }
        }
        if (succeeded == 0 && lastError != null) throw lastError;
        return List.copyOf(lots.values());
    }

    private TenderLot parseProcedureListing(JsonNode row, long base, String webPrefix, long now) {
        long rawId = row.path("id").asLong();
        if (rawId <= 0 || rawId > MAX_RAW_ID) return null;
        long deadline = TenderSource.parseDeadline(row.path("endDate").asText(""));
        if (deadline <= now) return null;
        long id = TenderSource.namespacedId(base, rawId);
        String number = firstNonBlank(TenderSource.text(row, "lotNumber", 40), String.valueOf(rawId));
        String title = localized(row.path("name"), 500);
        if (title.isEmpty()) title = "Cooperation № " + number;
        String buyer = localized(row.path("companyName"), 240);
        String region = localized(row.path("region"), 120);
        String cost = firstNonBlank(TenderSource.numberText(row, "startPrice"), TenderSource.numberText(row, "price"));
        return new TenderLot(id, KIND_PROCEDURES, number, title, buyer, region, cost, "UZS", deadline, "",
                List.of(), TenderLot.SOURCE_COOPERATION, webPrefix + rawId);
    }

    @Override
    public TenderLot details(int kind, TenderLot lot) throws IOException {
        if (kind != KIND_PROCEDURES) return lot;
        long id = lot.id();
        String url;
        boolean auction;
        if (id >= BASE_SELECTION) {
            url = CABINET + "selection/public/" + (id - BASE_SELECTION);
            auction = false;
        } else if (id >= BASE_TENDER) {
            url = CABINET + "tender/public/" + (id - BASE_TENDER);
            auction = false;
        } else if (id >= BASE_LOCAL_AUCTION) {
            url = CABINET + "local-auction/public/lots/" + (id - BASE_LOCAL_AUCTION);
            auction = true;
        } else {
            url = CABINET + "auction/public/lots/" + (id - BASE_AUCTION);
            auction = true;
        }
        JsonNode data = get(url).path("data");
        if (data.isMissingNode() || data.isNull()) return auction ? null : lot;
        int status = data.path("lotStatus").asInt(-1);
        if (auction && status != -1 && status != 6) return null;
        long deadline = TenderSource.parseDeadline(data.path("endDate").asText(""));
        if (deadline <= 0) deadline = lot.deadline();

        List<TenderLot.Line> lines = new ArrayList<>();
        JsonNode products = data.path("lotProducts");
        if (!products.isArray()) products = data.path("products");
        if (products.isArray()) {
            for (JsonNode p : products) {
                String code = TenderSource.text(p, "code", 32).replace('_', '-');
                Map<String, String> codes = new HashMap<>();
                if (CodeOption.valid("enkt", code)) codes.put("enkt", code);
                String ru = TenderSource.text(p.path("name"), "ru", 240);
                String uz = TenderSource.text(p.path("name"), "uz", 240);
                String primary = firstNonBlank(ru, firstNonBlank(uz, localized(p.path("name"), 240)));
                String alt = (!uz.isEmpty() && !uz.equalsIgnoreCase(primary)) ? uz : "";
                String qty = TenderSource.numberText(p, "quantity");
                String measure = localized(p.path("measure"), 32);
                String quantity = measure.isEmpty() ? qty : (qty.isEmpty() ? measure : qty + " " + measure);
                String desc = localized(p.path("description"), 600);
                if (!primary.isEmpty() || !codes.isEmpty()) {
                    lines.add(new TenderLot.Line(primary, "", desc, quantity, codes, alt));
                }
            }
        }
        String cost = firstNonBlank(TenderSource.numberText(data.path("generalInformation"), "startingPrice"), lot.cost());
        String buyer = firstNonBlank(localized(data.path("companyName"), 240), lot.buyer());
        String region = firstNonBlank(localized(data.path("region"), 120), lot.region());
        return new TenderLot(lot.id(), lot.type(), lot.number(), lot.title(), buyer, region,
                cost, lot.currency(), deadline, localized(data.path("description"), 800),
                lines, lot.source(), lot.url());
    }

    private List<TenderLot> scanShopTrades() throws IOException {
        Map<Long, TenderLot> lots = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        int succeeded = 0;
        IOException lastError = null;
        try {
            scanCabinetShop("eshop/lots/active", BASE_ESHOP, "https://new.cooperation.uz/active-trades?tab=eShop", now, lots);
            succeeded++;
        } catch (IOException ex) { lastError = ex; }
        try {
            scanCabinetShop("local-shop/lots/active", BASE_LOCAL_SHOP, "https://new.cooperation.uz/active-trades?tab=localShop", now, lots);
            succeeded++;
        } catch (IOException ex) { lastError = ex; }
        try {
            scanOcelotCatalog(now, lots);
            succeeded++;
        } catch (IOException ex) { lastError = ex; }
        if (succeeded == 0 && lastError != null) throw lastError;
        return List.copyOf(lots.values());
    }

    private void scanCabinetShop(String path, long base, String webUrl, long now, Map<Long, TenderLot> target) throws IOException {
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode root = get(CABINET + path + "?pageIndex=" + page + "&page=" + page + "&pageSize=50");
            JsonNode rows = root.path("data");
            if (!rows.isArray() || rows.isEmpty()) break;
            for (JsonNode row : rows) {
                long rawId = row.path("id").asLong();
                if (rawId <= 0 || rawId > MAX_RAW_ID) continue;
                long deadline = TenderSource.parseDeadline(row.path("endDate").asText(""));
                if (deadline <= now) continue;
                long id = TenderSource.namespacedId(base, rawId);
                String number = firstNonBlank(TenderSource.text(row, "lotNumber", 40), String.valueOf(rawId));
                JsonNode pName = row.path("productName");
                String ru = TenderSource.text(pName, "ru", 240);
                String uz = TenderSource.text(pName, "uz", 240);
                String primary = firstNonBlank(uz, ru);
                String alt = (!ru.isEmpty() && !ru.equalsIgnoreCase(primary)) ? ru : "";
                if (primary.isEmpty()) continue;
                String code = TenderSource.text(row, "enktCode", 32).replace('_', '-');
                Map<String, String> codes = new HashMap<>();
                if (CodeOption.valid("enkt", code)) codes.put("enkt", code);
                String qty = TenderSource.numberText(row, "quantity");
                String unit = localized(row.path("measure"), 32);
                String quantity = unit.isEmpty() ? qty : (qty.isEmpty() ? unit : qty + " " + unit);
                var line = new TenderLot.Line(primary, "", "", quantity, codes, alt);
                target.putIfAbsent(id, new TenderLot(id, KIND_SHOP_TRADES, number, primary,
                        "Cooperation E-Shop", "", "", "UZS", deadline, "",
                        List.of(line), TenderLot.SOURCE_COOPERATION, webUrl));
            }
            if (!root.path("pagination").path("hasNext").asBoolean(false)) break;
        }
    }

    private void scanOcelotCatalog(long now, Map<Long, TenderLot> target) throws IOException {
        int take = 100;
        int total = -1;
        for (int skip = 0; skip < 500 && (total < 0 || skip < total); skip += take) {
            JsonNode result = get(OCELOT_SHOP + "?take=" + take + "&skip=" + skip).path("result");
            JsonNode rows = result.path("result");
            if (!rows.isArray() || rows.isEmpty()) break;
            if (total < 0) total = result.path("count").asInt(rows.size());
            for (JsonNode row : rows) {
                if (row.path("statusId").asInt(6) != 6) continue;
                long deadline = TenderSource.parseDeadline(row.path("endDate").asText(""));
                if (deadline <= now) continue;
                String number = TenderSource.text(row, "lotNumber", 40);
                long rawId = TenderSource.trailingDigits(number);
                if (rawId <= 0 || rawId > MAX_RAW_ID) continue;
                String name = TenderSource.text(row, "productName", 240);
                if (name.isEmpty()) continue;
                Map<String, String> codes = new HashMap<>();
                String enkt = TenderSource.text(row, "lotEnkt", 32).replace('_', '-');
                if (CodeOption.valid("enkt", enkt)) codes.put("enkt", enkt);
                String tnved = TenderSource.text(row, "lotTnved", 16);
                if (CodeOption.valid("tnved", tnved)) codes.put("tnved", tnved);
                String qty = TenderSource.numberText(row, "quantity");
                String unit = TenderSource.text(row, "measureName", 32);
                String quantity = unit.isEmpty() ? qty : (qty.isEmpty() ? unit : qty + " " + unit);
                long id = TenderSource.namespacedId(BASE_ECATALOG, rawId);
                var line = new TenderLot.Line(name, "", "", quantity, codes);
                target.putIfAbsent(id, new TenderLot(id, KIND_SHOP_TRADES, number, name,
                        "Cooperation E-Catalog", "", "", "UZS", deadline, "",
                        List.of(line), TenderLot.SOURCE_COOPERATION,
                        "https://new.cooperation.uz/active-trades?tab=eCatalog"));
            }
            if (rows.size() < take) break;
        }
    }

    private static String localized(JsonNode node, int limit) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        if (node.isTextual()) return TenderSource.clip(node.asText(""), limit);
        for (String lang : List.of("uz", "ru", "cyrl", "en")) {
            String value = TenderSource.text(node, lang, limit);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b == null ? "" : b);
    }
}
