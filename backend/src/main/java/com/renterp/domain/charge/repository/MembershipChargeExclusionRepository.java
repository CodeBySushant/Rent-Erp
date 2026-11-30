package com.renterp.domain.charge.repository;

import com.renterp.domain.charge.entity.MembershipChargeExclusion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface MembershipChargeExclusionRepository
        extends JpaRepository<MembershipChargeExclusion, MembershipChargeExclusion.Key> {

    List<MembershipChargeExclusion> findByMembershipId(UUID membershipId);

    List<MembershipChargeExclusion> findByMembershipIdIn(Collection<UUID> membershipIds);

    @Modifying
    @Query("delete from MembershipChargeExclusion e where e.membershipId = :membershipId")
    void deleteByMembershipId(@Param("membershipId") UUID membershipId);
}
