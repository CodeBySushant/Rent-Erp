package com.renterp.domain.meterreading.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

/**
 * Batch 36 (V43): the owner skipped a meter's monthly reading for the period
 * that closes on {@code periodCloseBs} (the bill date). Nothing is billed from
 * that meter that month; the next reading's units cover both months.
 */
@Entity
@Table(name = "meter_reading_skips")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MeterReadingSkip extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "meter_id", nullable = false, columnDefinition = "uuid")
    private UUID meterId;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    @Column(name = "period_close_bs", nullable = false, length = 10)
    private String periodCloseBs;

    @Column(name = "skipped_by", columnDefinition = "uuid")
    private UUID skippedBy;
}
