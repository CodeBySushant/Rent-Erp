package com.renterp.domain.payment.repository;

import com.renterp.domain.payment.entity.Payment;
import com.renterp.domain.payment.entity.Payment.Status;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    /** The payment, locked for the rest of the transaction (approve / reject / cancel). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

    Optional<Payment> findBySubmittedByAndIdempotencyKey(UUID submittedBy, String idempotencyKey);

    List<Payment> findByBillIdOrderByCreatedAtDesc(UUID billId);

    /** Batch 32: payments sent for a bill or applied to it (after a carry-forward). */
    @Query("select p from Payment p where p.billId = :bid or p.appliedBillId = :bid order by p.createdAt desc")
    List<Payment> findForBill(@Param("bid") UUID billId);

    /**
     * Batch 32: a receipt waiting for the owner on this bill or on an older bill
     * whose balance was carried onto it.
     */
    @Query("select case when count(p) > 0 then true else false end from Payment p where p.status = :status "
            + "and (p.billId = :bid or p.billId in (select b.id from TenantBill b where b.carriedToBillId = :bid))")
    boolean existsWaitingFor(@Param("bid") UUID billId, @Param("status") Status status);

    Page<Payment> findByPropertyIdAndStatus(UUID propertyId, Status status, Pageable pageable);

    Page<Payment> findByPropertyId(UUID propertyId, Pageable pageable);

    Page<Payment> findByMembershipIdIn(Collection<UUID> membershipIds, Pageable pageable);

    boolean existsByBillIdAndStatus(UUID billId, Status status);

    // Batch 31: the newest receipt of a bill in a status (the rejected one a
    // new receipt replaces), and whether a receipt was already sent again.
    Optional<Payment> findFirstByBillIdAndSourceAndStatusOrderByCreatedAtDesc(
            UUID billId, com.renterp.domain.payment.entity.Payment.Source source, Status status);

    Optional<Payment> findFirstByReplacesPaymentId(UUID replacesPaymentId);

    /** Payments in the given statuses against bills of this billing run. */
    @Query("select count(p) from Payment p, TenantBill b where (p.billId = b.id or p.appliedBillId = b.id) "
            + "and b.billingRunId = :runId and p.status in :statuses")
    long countForRun(@Param("runId") UUID runId, @Param("statuses") Collection<Status> statuses);

    long countByPropertyIdAndStatus(UUID propertyId, Status status);

    boolean existsByMembershipIdAndStatus(UUID membershipId, Status status);
}
