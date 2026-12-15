package com.renterp.domain.moveout.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
 * Batch 38 (V45): how the owner closed one of the leaver's meters (CR-49,
 * CR-61, MR-010). {@code fromBs .. toBs} is the leaver's unbilled stretch.
 * <ul>
 *   <li>READING: the closing reading ({@code readingId}) cuts the meter;
 *       {@code units} is the leaver's equal share of every stretch up to it.</li>
 *   <li>ESTIMATE: {@code units} is the estimate - final; the others on the
 *       meter are capped at the stretch units minus it.</li>
 *   <li>PROCEED_WITHOUT: no reading; {@code days} of the leaver's electricity
 *       are billed to nobody.</li>
 * </ul>
 * The monthly run reads these rows so the stayers never pay the leaver's part.
 */
@Entity
@Table(name = "move_out_meters")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MoveOutMeter extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "move_out_id", nullable = false, columnDefinition = "uuid")
    private UUID moveOutId;

    @Column(name = "meter_id", nullable = false, columnDefinition = "uuid")
    private UUID meterId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Mode mode;

    @Column(name = "from_bs", nullable = false, length = 10)
    private String fromBs;

    @Column(name = "to_bs", nullable = false, length = 10)
    private String toBs;

    @Column(name = "reading_id", columnDefinition = "uuid")
    private UUID readingId;

    @Column(precision = 12, scale = 2)
    private BigDecimal units;

    private Integer days;

    @Column(length = 300)
    private String basis;

    public enum Mode { READING, ESTIMATE, PROCEED_WITHOUT }
}
