package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** International donor-funded procurement notices for Uzbekistan (World Bank & EBRD ECEPP). */
@Component
class InternationalTenderClient implements TenderSource {
    static final int KIND = 8;
    static final long BASE_WORLDBANK = 800_000_000_000L;
    static final long BASE_EBRD = 810_000_000_000L;

    private static final String WB_URL =
            "https://search.worldbank.org/api/v2/procnotices?format=json&project_ctry_code=UZ&rows=100&os=0&srt=noticedate&order=desc";
    private static final String EBRD_URL = "https://ecepp.ebrd.com/delta/noticeSearchResults.html?country=UZ";
    private static final int MAX_WB_BODY = 4 * 1024 * 1024;
    private static final int MAX_EBRD_BODY = 10 * 1024 * 1024;
    private static final Pattern EBRD_ID = Pattern.compile("displayNoticeId=(\\d+)");
    private static final Pattern EBRD_DATE = Pattern.compile("(\\d{2}/\\d{2}/\\d{4}\\s+\\d{2}:\\d{2})");
    private static final DateTimeFormatter EBRD_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final ZoneId UK_ZONE = ZoneId.of("Europe/London");

    private final ObjectMapper json;

    InternationalTenderClient(ObjectMapper json) {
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

    @Override
    public int refreshMinutes(int kind) {
        return 30;
    }

    JsonNode fetchWorldBank() throws IOException {
        try {
            var response = Jsoup.connect(WB_URL).timeout(15000).maxBodySize(MAX_WB_BODY + 1)
                    .userAgent("SkladMarket/1.0").ignoreContentType(true).followRedirects(false)
                    .header("Accept", "application/json").execute();
            if (response.statusCode() != 200) throw new IOException("World Bank unavailable: " + response.statusCode());
            byte[] bytes = response.bodyAsBytes();
            if (bytes.length > MAX_WB_BODY) throw new IOException("Oversized World Bank response");
            return json.readTree(bytes);
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    Document fetchEbrd() throws IOException {
        try {
            var response = Jsoup.connect(EBRD_URL).timeout(20000).maxBodySize(MAX_EBRD_BODY + 1)
                    .userAgent("SkladMarket/1.0").ignoreContentType(true).followRedirects(true).execute();
            if (response.statusCode() != 200) throw new IOException("EBRD unavailable: " + response.statusCode());
            byte[] bytes = response.bodyAsBytes();
            if (bytes.length > MAX_EBRD_BODY) throw new IOException("Oversized EBRD response");
            return Jsoup.parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), EBRD_URL);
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
        try {
            parseWorldBank(fetchWorldBank(), now, lots);
            succeeded++;
        } catch (IOException ex) { lastError = ex; }
        try {
            parseEbrd(fetchEbrd(), now, lots);
            succeeded++;
        } catch (IOException ex) { lastError = ex; }
        if (succeeded == 0 && lastError != null) throw lastError;
        return List.copyOf(lots.values());
    }

    void parseWorldBank(JsonNode root, long now, Map<Long, TenderLot> target) {
        JsonNode rows = root.path("procnotices");
        if (!rows.isArray()) return;
        for (JsonNode row : rows) {
            String noticeType = TenderSource.text(row, "notice_type", 80);
            if (noticeType.toLowerCase(Locale.ROOT).contains("award")) continue;
            if (!"Published".equalsIgnoreCase(row.path("notice_status").asText("Published"))) continue;
            long deadline = TenderSource.parseDeadline(row.path("submission_deadline_date").asText(""));
            if (deadline <= now) continue;
            String noticeId = TenderSource.text(row, "id", 40);
            long rawId = TenderSource.trailingDigits(noticeId);
            if (rawId <= 0 || rawId > MAX_RAW_ID) continue;
            String title = TenderSource.text(row, "bid_description", 500);
            if (title.isEmpty()) title = TenderSource.text(row, "project_name", 500);
            if (title.isEmpty()) continue;
            // Never copy personal contacts (contact_email, contact_phone_no, contact_name).
            String buyer = TenderSource.text(row, "contact_organization", 240);
            String desc = TenderSource.text(row, "project_name", 600);
            String number = TenderSource.text(row, "bid_reference_no", 40);
            if (number.isEmpty()) number = noticeId;
            long id = TenderSource.namespacedId(BASE_WORLDBANK, rawId);
            var line = new TenderLot.Line(TenderSource.clip(title, 240), noticeType, desc, "", Map.of());
            target.putIfAbsent(id, new TenderLot(id, KIND, number, title, buyer, "Uzbekistan",
                    "", "USD", deadline, desc, List.of(line), TenderLot.SOURCE_WORLDBANK,
                    "https://projects.worldbank.org/en/projects-operations/procurement-detail/" + noticeId));
        }
    }

    void parseEbrd(Document doc, long now, Map<Long, TenderLot> target) {
        for (Element tr : doc.select("tr")) {
            Elements tds = tr.select("td");
            if (tds.size() < 6) continue;
            String rowText = tr.text();
            if (!rowText.toLowerCase(Locale.ROOT).contains("uzbekistan")) continue;
            boolean open = false;
            for (Element td : tds) {
                if ("open".equalsIgnoreCase(td.text().strip())) {
                    open = true;
                    break;
                }
            }
            if (!open) continue;
            Element link = tr.selectFirst("a[href*=displayNoticeId=]");
            if (link == null) continue;
            Matcher idMatch = EBRD_ID.matcher(link.attr("href"));
            if (!idMatch.find()) continue;
            long rawId = Long.parseLong(idMatch.group(1));
            if (rawId <= 0 || rawId > MAX_RAW_ID) continue;

            // Find the latest valid UK-time deadline cell in this row.
            long deadline = 0;
            for (Element td : tds) {
                Matcher dm = EBRD_DATE.matcher(td.text());
                if (dm.find()) {
                    try {
                        long ts = LocalDateTime.parse(dm.group(1), EBRD_FORMAT).atZone(UK_ZONE).toInstant().toEpochMilli();
                        if (ts > deadline) deadline = ts;
                    } catch (Exception ignored) { }
                }
            }
            if (deadline <= now) continue;

            String title = TenderSource.clip(link.text(), 500);
            if (title.isEmpty()) continue;
            String noticeType = tds.size() > 1 ? TenderSource.clip(tds.get(1).text(), 120) : "";
            String buyer = extractEbrdBuyer(tds);
            long id = TenderSource.namespacedId(BASE_EBRD, rawId);
            var line = new TenderLot.Line(TenderSource.clip(title, 240), noticeType, buyer, "", Map.of());
            target.putIfAbsent(id, new TenderLot(id, KIND, String.valueOf(rawId), title, buyer, "Uzbekistan",
                    "", "EUR", deadline, noticeType, List.of(line), TenderLot.SOURCE_EBRD,
                    "https://ecepp.ebrd.com/delta/viewNotice.html?displayNoticeId=" + rawId));
        }
    }

    private static String extractEbrdBuyer(Elements tds) {
        for (int i = tds.size() - 1; i >= 0; i--) {
            String t = tds.get(i).text().strip();
            if (t.startsWith("[") && t.endsWith("]")) {
                String[] parts = t.substring(1, t.length() - 1).split(",");
                if (parts.length > 7 && !parts[7].isBlank()) return TenderSource.clip(parts[7], 240);
                if (parts.length > 0 && !parts[0].isBlank()) return TenderSource.clip(parts[0], 240);
            }
        }
        return "EBRD";
    }
}
