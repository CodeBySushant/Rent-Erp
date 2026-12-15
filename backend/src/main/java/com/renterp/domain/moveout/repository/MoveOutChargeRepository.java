package com.renterp.domain.moveout.repository;

import com.renterp.domain.moveout.entity.MoveOutCharge;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface MoveOutChargeRepository extends JpaRepository<MoveOutCharge, UUID> {

    List<MoveOutCharge> findByMoveOutIdOrderByCreatedAtAsc(UUID moveOutId);
}
