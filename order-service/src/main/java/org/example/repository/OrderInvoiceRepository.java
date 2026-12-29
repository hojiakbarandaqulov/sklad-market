package org.example.repository;

import org.example.entity.OrderInvoice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface OrderInvoiceRepository extends JpaRepository<OrderInvoice,Long> {
    @Query("""
        select invoice from OrderInvoice invoice
        where invoice.status = 'ISSUED'
          and (invoice.debtorId = :buyerId or (invoice.debtorId is null and invoice.orderId in (
              select o.id from Order o where o.buyerId = :buyerId
          )))
        order by invoice.orderId desc
        """)
    List<OrderInvoice> findIssuedByBuyer(@Param("buyerId") Long buyerId);

    @Query("""
        select i from OrderInvoice i, Order o, OrderPayment p
        where i.orderId = o.id and p.orderId = o.id and o.companyId = :companyId
          and i.status = 'ISSUED' and p.reviewStatus = 'PENDING'
        order by p.createdAt, p.id
        """)
    List<OrderInvoice> findPendingReviews(@Param("companyId") Long companyId);

    @Query("""
        select invoice
        from OrderInvoice invoice
        where invoice.status = 'ISSUED'
          and invoice.orderId in (
              select o.id
              from Order o
              where o.companyId = :companyId
          )
        """)
    List<OrderInvoice> findIssuedByCompanyId(@Param("companyId") Long companyId);
}
