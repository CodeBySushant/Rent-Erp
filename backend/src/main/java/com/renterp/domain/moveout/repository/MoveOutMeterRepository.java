package com.renterp.domain.moveout.repository;

import com.renterp.domain.moveout.entity.MoveOutMeter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MoveOutMeterRepository extends JpaRepository<MoveOutMeter, UUID> {

    List<MoveOutMeter> findByMoveOutId(UUID moveOutId);

    Optional<MoveOutMeter> findByMoveOutIdAndMeterId(UUID moveOutId, UUID meterId);

    /**
     * Closed meters of live move-outs (not cancelled, rejected or replaced)
     * whose leaver's stretch ends inside {@code (fromBs, toBs]}: the monthly
     * run takes the leaver's part out of what the stayers pay.
     */
    @Query("""
        select mm from MoveOutMeter mm, MoveOut mo
        where mo.id = mm.moveOutId and mm.meterId = :meterId
          and mo.status in (com.renterp.domain.moveout.entity.MoveOut$Status.APPROVED,
                            com.renterp.domain.moveout.entity.MoveOut$Status.VACATED,
                            com.renterp.domain.moveout.entity.MoveOut$Status.SETTLED)
          and mm.toBs > :fromBs and mm.toBs <= :toBs
    """)
    List<MoveOutMeter> findClosedInWindow(@Param("meterId") UUID meterId, @Param("fromBs") String fromBs,
                                          @Param("toBs") String toBs);
}
