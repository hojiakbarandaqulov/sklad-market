package org.example.ai.tender;

import java.util.List;
import java.util.Map;

/** The public fields that may leave the collector. Never copy contacts or attachments. */
public record TenderLot(long id, int type, String number, String title, String buyer, String region,
                        String cost, String currency, long deadline, String description, List<Line> lines) {
    public record Line(String name, String category, String description, String quantity, Map<String, String> codes) {}
}
