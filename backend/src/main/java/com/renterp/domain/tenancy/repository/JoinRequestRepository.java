package com.renterp.domain.tenancy.repository;

import com.renterp.domain.tenancy.entity.JoinRequest;
import com.renterp.domain.tenancy.entity.JoinRequest.JoinRequestStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

@Repository
public interface JoinRequestRepository extends JpaRepository<JoinRequest, UUID> {

    // The active-PENDING partial-unique index enforces at most one row with these
    // criteria. Used for T2 re-request check and idempotency on POST.
    Optional<JoinRequest> findByTenantProfileIdAndPropertyIdAndStatus(
            UUID tenantProfileId, UUID propertyId, JoinRequestStatus status);

    /** The request, locked for the transaction (approving it through Add Tenant). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from JoinRequest j where j.id = :id")
    Optional<JoinRequest> findByIdForUpdate(@Param("id") UUID id);

    Page<JoinRequest> findByPropertyId(UUID propertyId, Pageable pageable);
    Page<JoinRequest> findByPropertyIdAndStatus(UUID propertyId, JoinRequestStatus status, Pageable pageable);
    Page<JoinRequest> findByTenantProfileId(UUID tenantProfileId, Pageable pageable);

    /** Every property this tenant profile has asked to join. */
    @Query(
            "select distinct j.propertyId from JoinRequest j where j.tenantProfileId = :profileId")
    List<UUID> findPropertyIdsByTenantProfileId(
            @Param("profileId") UUID profileId);

    /**
     * Marks every PENDING request past its expiry, or sent before [cutoff]
     * (now minus the TTL), as EXPIRED. Returns how many changed.
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update JoinRequest j set j.status = :expired, j.version = j.version + 1 "
            + "where j.status = :pending and (j.expiresAt < :now or j.requestedAt < :cutoff)")
    int expirePending(@Param("pending") JoinRequest.JoinRequestStatus pending,
                      @Param("expired") JoinRequest.JoinRequestStatus expired,
                      @Param("now") java.time.Instant now,
                      @Param("cutoff") java.time.Instant cutoff);

    /** Batch 36: decided requests of one tenant at one property since a time, newest first (cooldown). */
    List<JoinRequest> findByTenantProfileIdAndPropertyIdAndStatusInAndRespondedAtAfterOrderByRespondedAtDesc(
            UUID tenantProfileId, UUID propertyId, java.util.Collection<JoinRequestStatus> statuses,
            java.time.Instant after);
}
