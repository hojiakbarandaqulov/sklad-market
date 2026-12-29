package org.example.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.example.dto.order.SaleRequest;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Getter
@Setter
@Table(name = "order_payments", uniqueConstraints =
        @UniqueConstraint(name = "uk_order_payment_key", columnNames = {"order_id", "idempotency_key"}))
public class OrderPayment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long orderId;
    @Column(nullable = false, length = 128)
    private String idempotencyKey;
    @Column(nullable = false, precision = 38, scale = 6)
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SaleRequest.PaymentMethod paymentMethod;
    @Column(nullable = false, length = 2000)
    private String attachmentIds;
    @Column(nullable = false)
    private Long createdBy;
    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false, length = 16)
    private String reviewStatus = "CONFIRMED";

    @Column(nullable = false)
    private int receiptCount;

    private java.time.LocalDate paymentDate;
    @Column(length = 100)
    private String operationNumber;
    @Column(length = 500)
    private String rejectionReason;
    private Instant reviewedAt;
}
