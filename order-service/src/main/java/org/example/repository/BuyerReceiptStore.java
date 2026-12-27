package org.example.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class BuyerReceiptStore {
    private final JdbcTemplate jdbc;

    public record Receipt(String mime, byte[] bytes) {}

    public void save(Long paymentId, List<Receipt> files) {
        for (int i = 0; i < files.size(); i++) {
            Receipt file = files.get(i);
            jdbc.update("insert into buyer_payment_receipts (payment_id, position_no, mime_type, content) values (?,?,?,?)",
                    paymentId, i, file.mime(), file.bytes());
        }
    }

    public Optional<Receipt> find(Long paymentId, int index) {
        return jdbc.query("select mime_type, content from buyer_payment_receipts where payment_id = ? and position_no = ?",
                (rs, row) -> new Receipt(rs.getString(1), rs.getBytes(2)), paymentId, index).stream().findFirst();
    }
}
