package com.renterp.domain.identity.repository;

import com.renterp.domain.identity.entity.IdentityReverificationRequest;
import com.renterp.domain.identity.entity.IdentityReverificationRequest.Side;
import com.renterp.domain.identity.entity.IdentityReverificationRequest.Status;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface IdentityReverificationRepository extends JpaRepository<IdentityReverificationRequest, UUID> {

    /** The user's open (PENDING or APPROVED) request on a side, if any. */
    Optional<IdentityReverificationRequest> findFirstByUserIdAndSideAndStatusIn(
            UUID userId, Side side, Collection<Status> statuses);

    /** The user's latest request on a side (to show a rejection). */
    Optional<IdentityReverificationRequest> findFirstByUserIdAndSideOrderByRequestedAtDesc(UUID userId, Side side);

    Page<IdentityReverificationRequest> findByStatus(Status status, Pageable pageable);
}
