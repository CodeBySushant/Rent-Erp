package com.renterp.domain.meterreading.repository;

import com.renterp.domain.meterreading.entity.MeterReadingSkip;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface MeterReadingSkipRepository extends JpaRepository<MeterReadingSkip, UUID> {

    Optional<MeterReadingSkip> findByMeterIdAndPeriodCloseBs(UUID meterId, String periodCloseBs);

    boolean existsByMeterIdAndPeriodCloseBs(UUID meterId, String periodCloseBs);
}
