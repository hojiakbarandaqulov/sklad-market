package org.example.repository;

import org.example.entity.OrderPayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface OrderPaymentRepository extends JpaRepository<OrderPayment, Long> {
    Optional<OrderPayment> findByIdAndOrderId(Long id, Long orderId);
    boolean existsByOrderIdAndReviewStatus(Long orderId, String reviewStatus);
    List<OrderPayment> findByOrderIdInOrderByCreatedAtAscIdAsc(List<Long> orderIds);
    Optional<OrderPayment> findByOrderIdAndIdempotencyKey(Long orderId, String idempotencyKey);
    List<OrderPayment> findByOrderIdOrderByCreatedAtAscIdAsc(Long orderId);

    @Query("select coalesce(sum(p.amount), 0) from OrderPayment p where p.orderId = :orderId and p.reviewStatus = 'CONFIRMED'")
    BigDecimal sumByOrderId(@Param("orderId") Long orderId);

    @Query("""
            select p.orderId as orderId, sum(p.amount) as amount
            from OrderPayment p
            where p.reviewStatus = 'CONFIRMED'
              and p.orderId in (select o.id from Order o where o.companyId = :companyId)
            group by p.orderId
            """)
    List<PaymentTotal> totalsByCompany(@Param("companyId") Long companyId);

    interface PaymentTotal {
        Long getOrderId();
        BigDecimal getAmount();
    }
}
