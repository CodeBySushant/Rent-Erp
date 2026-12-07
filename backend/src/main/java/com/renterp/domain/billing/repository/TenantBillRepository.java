package com.renterp.domain.billing.repository;

import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.entity.TenantBill.Status;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface TenantBillRepository extends JpaRepository<TenantBill, UUID> {

    List<TenantBill> findByBillingRunId(UUID billingRunId);

    Page<TenantBill> findByMembershipId(UUID membershipId, Pageable pageable);

    // T7 first-bill detection + T8 advance ledger both need the membership's non-cancelled
    // bill history.
    List<TenantBill> findByMembershipIdAndStatusNot(UUID membershipId, Status status);

    Page<TenantBill> findByMembershipIdAndStatusNot(UUID membershipId, Status status, Pageable pageable);

    long countByMembershipIdAndStatusNot(UUID membershipId, Status status);

    /**
     * Batch 32: the tenancy's issued bills from months before {@code beforeMonth}
     * that still owe money and have not been carried forward, oldest first.
     */
    @org.springframework.data.jpa.repository.Query("""
            select b from TenantBill b
            where b.membershipId = :mid and b.status = :issued
              and b.supersededByBillId is null and b.carriedToBillId is null
              and b.balanceDue > 0 and b.billingMonthBs < :beforeMonth
            order by b.billingMonthBs asc, b.createdAt asc
            """)
    List<TenantBill> findCarryable(@org.springframework.data.repository.query.Param("mid") UUID membershipId,
                                   @org.springframework.data.repository.query.Param("beforeMonth") String beforeMonth,
                                   @org.springframework.data.repository.query.Param("issued") Status issued);

    default List<TenantBill> findCarryable(UUID membershipId, String beforeMonth) {
        return findCarryable(membershipId, beforeMonth, Status.ISSUED);
    }

    /** {@link #findCarryable}, with the rows locked for the sending transaction. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("""
            select b from TenantBill b
            where b.membershipId = :mid and b.status = :issued
              and b.supersededByBillId is null and b.carriedToBillId is null
              and b.balanceDue > 0 and b.billingMonthBs < :beforeMonth
            order by b.billingMonthBs asc, b.createdAt asc
            """)
    List<TenantBill> findCarryableForUpdate(@org.springframework.data.repository.query.Param("mid") UUID membershipId,
                                            @org.springframework.data.repository.query.Param("beforeMonth") String beforeMonth,
                                            @org.springframework.data.repository.query.Param("issued") Status issued);

    default List<TenantBill> findCarryableForUpdate(UUID membershipId, String beforeMonth) {
        return findCarryableForUpdate(membershipId, beforeMonth, Status.ISSUED);
    }

    /** Batch 32: bills whose balance was moved onto {@code billId}. */
    List<TenantBill> findByCarriedToBillId(UUID billId);

    /** The bill, locked for the rest of the transaction (applying a payment). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select b from TenantBill b where b.id = :id")
    java.util.Optional<TenantBill> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") UUID id);
}
