package com.renterp.domain.tenancy.repository;

import com.renterp.domain.tenancy.entity.RoomChange;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface RoomChangeRepository extends JpaRepository<RoomChange, UUID> {

    List<RoomChange> findByMembershipIdOrderByEffectiveBsDescCreatedAtDesc(UUID membershipId);

    List<RoomChange> findByPropertyIdAndEffectiveBsGreaterThanEqual(UUID propertyId, String effectiveBs);

    List<RoomChange> findByEffectiveBsGreaterThanEqual(String effectiveBs);
}
