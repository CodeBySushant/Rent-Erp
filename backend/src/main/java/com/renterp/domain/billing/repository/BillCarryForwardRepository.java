package com.renterp.domain.billing.repository;

import com.renterp.domain.billing.entity.BillCarryForward;
import com.renterp.domain.billing.entity.BillCarryForward.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BillCarryForwardRepository extends JpaRepository<BillCarryForward, UUID> {

    List<BillCarryForward> findByToBillIdAndStatus(UUID toBillId, Status status);

    Optional<BillCarryForward> findFirstByFromBillIdAndStatus(UUID fromBillId, Status status);

    List<BillCarryForward> findByMembershipIdOrderByCreatedAtDesc(UUID membershipId);
}
