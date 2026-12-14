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

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Batch 37 (V44): the owner rejected a tenant's monthly reading. The pending
 * reading is removed from the chain so the tenant can send a new one; this row
 * keeps what was sent and the owner's reason.
 */
@Entity
@Table(name = "meter_reading_rejections")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MeterReadingRejection extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "meter_id", nullable = false, columnDefinition = "uuid")
    private UUID meterId;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    /** The bill date of the reading period the rejected reading belonged to. */
    @Column(name = "period_close_bs", nullable = false, length = 10)
    private String periodCloseBs;

    @Column(name = "reading_value", nullable = false, precision = 12, scale = 2)
    private BigDecimal readingValue;

    @Column(name = "reading_date_bs", nullable = false, length = 20)
    private String readingDateBs;

    @Column(name = "photo_url", length = 500)
    private String photoUrl;

    @Column(name = "submitted_by", columnDefinition = "uuid")
    private UUID submittedBy;

    @Column(nullable = false, length = 300)
    private String reason;

    @Column(name = "rejected_by", columnDefinition = "uuid")
    private UUID rejectedBy;
}
