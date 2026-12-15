package com.renterp.domain.tenantfinance.repository;

import com.renterp.domain.tenantfinance.entity.DepositRefund;
import com.renterp.domain.tenantfinance.entity.DepositRefund.Status;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DepositRefundRepository extends JpaRepository<DepositRefund, UUID> {

    List<DepositRefund> findByMembershipIdOrderByCreatedAtDesc(UUID membershipId);

    List<DepositRefund> findByMembershipIdAndStatus(UUID membershipId, Status status);

    boolean existsByMembershipIdAndStatus(UUID membershipId, Status status);

    List<DepositRefund> findByStatus(Status status);

    /** Batch 38: the file is the proof of a refund to this user's own tenancy. */
    @Query("""
        select count(r) > 0 from DepositRefund r, TenantPropertyMembership m, TenantProfile p
        where r.proofFileId = :fileId and m.id = r.membershipId and p.id = m.tenantProfileId and p.userId = :userId
    """)
    boolean isProofForTenant(@Param("fileId") UUID fileId, @Param("userId") UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from DepositRefund r where r.id = :id")
    Optional<DepositRefund> findByIdForUpdate(@Param("id") UUID id);
}
