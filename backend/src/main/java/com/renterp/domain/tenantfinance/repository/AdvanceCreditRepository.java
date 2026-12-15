package com.renterp.domain.tenantfinance.repository;

import com.renterp.domain.tenantfinance.entity.AdvanceCredit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AdvanceCreditRepository extends JpaRepository<AdvanceCredit, UUID> {

    List<AdvanceCredit> findByMembershipIdOrderByCreatedAtDesc(UUID membershipId);

    List<AdvanceCredit> findByMembershipIdAndStatus(UUID membershipId, AdvanceCredit.Status status);

    List<AdvanceCredit> findByPropertyIdAndStatusOrderByCreatedAtAsc(UUID propertyId, AdvanceCredit.Status status);

    boolean existsByMembershipIdAndStatus(UUID membershipId, AdvanceCredit.Status status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AdvanceCredit c where c.id = :id")
    Optional<AdvanceCredit> findByIdForUpdate(@Param("id") UUID id);
}
