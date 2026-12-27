package org.example.service.impl;

import java.util.HexFormat;

final class BuyerReceiptType {
    private BuyerReceiptType() {}

    static String detect(byte[] data) {
        if (data.length < 12) return null;
        String prefix = HexFormat.of().formatHex(data, 0, 12);
        if (prefix.startsWith("89504e470d0a1a0a")) return "image/png";
        if (prefix.startsWith("ffd8ff")) return "image/jpeg";
        if (prefix.startsWith("255044462d")) return "application/pdf";
        if (prefix.startsWith("52494646") && prefix.endsWith("57454250")) return "image/webp";
        return null;
    }
}
