package org.example.ai.tender;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/** The public fields that may leave the collector. Never copy contacts or attachments. */
public record TenderLot(long id, int type, String number, String title, String buyer, String region,
                        String cost, String currency, long deadline, String description, List<Line> lines,
                        String source, String url) {

    public static final String SOURCE_UZEX_ETENDER = "uzex_etender";
    public static final String SOURCE_UZEX_XARID = "uzex_xarid";
    public static final String SOURCE_XT_XARID = "xt_xarid";
    public static final String SOURCE_COOPERATION = "cooperation";
    public static final String SOURCE_WORLDBANK = "worldbank";
    public static final String SOURCE_EBRD = "ebrd";

    public TenderLot {
        number = number == null ? "" : number;
        title = title == null ? "" : title;
        buyer = buyer == null ? "" : buyer;
        region = region == null ? "" : region;
        cost = cost == null ? "" : cost;
        currency = currency == null ? "" : currency;
        description = description == null ? "" : description;
        lines = lines == null ? List.of() : List.copyOf(lines);
        if (source == null || source.isBlank()) source = SOURCE_UZEX_ETENDER;
        if (url == null || url.isBlank()) {
            url = id > 0 && SOURCE_UZEX_ETENDER.equals(source) ? "https://etender.uzex.uz/lot/" + id : "";
        }
    }

    public TenderLot(long id, int type, String number, String title, String buyer, String region,
                     String cost, String currency, long deadline, String description, List<Line> lines) {
        this(id, type, number, title, buyer, region, cost, currency, deadline, description, lines,
                SOURCE_UZEX_ETENDER, id > 0 ? "https://etender.uzex.uz/lot/" + id : "");
    }

    public record Line(String name, String category, String description, String quantity, Map<String, String> codes,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) String altName) {
        public Line {
            name = name == null ? "" : name;
            category = category == null ? "" : category;
            description = description == null ? "" : description;
            quantity = quantity == null ? "" : quantity;
            codes = codes == null ? Map.of() : Map.copyOf(codes);
            altName = altName == null ? "" : altName;
        }

        public Line(String name, String category, String description, String quantity, Map<String, String> codes) {
            this(name, category, description, quantity, codes, "");
        }
    }
}
