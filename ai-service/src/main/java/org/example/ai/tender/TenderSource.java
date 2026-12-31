package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;

/** One public procurement feed integrated into the seller tender collector. */
interface TenderSource {
    ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    long MAX_RAW_ID = 9_999_999_999L;

    /** Feed kinds registered in {@code ai_tender_feed} that this source owns. */
    List<Integer> kinds();

    /** True when {@link #scan(int)} already returns complete lines and needs no per-lot detail call. */
    default boolean completeOnScan(int kind) {
        return false;
    }

    /** Minutes to hold the feed lease after a successful scan. */
    default int refreshMinutes(int kind) {
        return 5;
    }

    List<TenderLot> scan(int kind) throws IOException, InterruptedException;

    default TenderLot details(int kind, TenderLot lot) throws IOException, InterruptedException {
        return lot;
    }

    static long namespacedId(long base, long rawId) {
        if (rawId <= 0 || rawId > MAX_RAW_ID) throw new IllegalArgumentException("Out-of-range lot id: " + rawId);
        return base + rawId;
    }

    static String clip(String value, int limit) {
        if (value == null) return "";
        String clean = value.replace('\0', ' ').replaceAll("\\s+", " ").strip();
        return clean.substring(0, Math.min(limit, clean.length()));
    }

    static String text(JsonNode node, String field, int limit) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull() || value.isContainerNode()) return "";
        return clip(value.asText(""), limit);
    }

    static String numberText(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return "";
        if (value.isNumber()) {
            BigDecimal bd = value.decimalValue().stripTrailingZeros();
            return bd.scale() < 0 ? bd.setScale(0).toPlainString() : bd.toPlainString();
        }
        String raw = value.asText("").strip();
        if (raw.isEmpty()) return "";
        try {
            BigDecimal bd = new BigDecimal(raw).stripTrailingZeros();
            return bd.scale() < 0 ? bd.setScale(0).toPlainString() : bd.toPlainString();
        } catch (NumberFormatException ignored) {
            return clip(raw, 36);
        }
    }

    static String normalizeCurrency(String raw) {
        if (raw == null || raw.isBlank()) return "UZS";
        String s = raw.strip();
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("сум") || lower.equals("сўм") || lower.equals("so'm") || lower.equals("so‘m")
                || lower.equals("uzs") || lower.contains("узбекский сум")) return "UZS";
        return clip(s.toUpperCase(java.util.Locale.ROOT), 8);
    }

    static long parseDeadline(String raw) {
        if (raw == null || raw.isBlank()) return 0;
        String s = raw.strip();
        try {
            if (s.endsWith("Z") || s.matches(".*[+-]\\d{2}:?\\d{2}$")) {
                return OffsetDateTime.parse(s).toInstant().toEpochMilli();
            }
            if (s.length() == 10 && s.charAt(4) == '-' && s.charAt(7) == '-') {
                return LocalDate.parse(s).atTime(23, 59).atZone(TASHKENT).toInstant().toEpochMilli();
            }
            return LocalDateTime.parse(s).atZone(TASHKENT).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            return 0;
        }
    }

    static long trailingDigits(String value) {
        if (value == null) return 0;
        String digits = value.replaceAll("\\D", "");
        if (digits.isEmpty() || digits.length() > 10) return 0;
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
