package com.renterp.domain.meterreading.repository;

import com.renterp.domain.meterreading.entity.MeterReadingRejection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface MeterReadingRejectionRepository extends JpaRepository<MeterReadingRejection, UUID> {

    /** The latest rejection of a meter's reading in one reading period. */
    Optional<MeterReadingRejection> findFirstByMeterIdAndPeriodCloseBsOrderByCreatedAtDesc(UUID meterId,
                                                                                            String periodCloseBs);
}
