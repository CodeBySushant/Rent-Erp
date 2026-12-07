package com.renterp.domain.billing.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Batch 32 (V40): one move of an older bill's unpaid balance onto a newer bill
 * ("Previous balance"). The audit trail of carry-forward: never deleted; a
 * cancelled run marks its moves REVERSED and gives the money back to the older
 * bill. The database allows one ACTIVE move per older bill.
 */
@Entity
@Table(name = "bill_carry_forwards")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class BillCarryForward extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    @Column(name = "membership_id", nullable = false, columnDefinition = "uuid")
    private UUID membershipId;

    @Column(name = "from_bill_id", nullable = false, columnDefinition = "uuid")
    private UUID fromBillId;

    @Column(name = "to_bill_id", nullable = false, columnDefinition = "uuid")
    private UUID toBillId;

    @Column(name = "from_month_bs", nullable = false, length = 7)
    private String fromMonthBs;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Status status = Status.ACTIVE;

    @Column(name = "reversed_at")
    private Instant reversedAt;

    @Column(name = "reversal_reason", columnDefinition = "TEXT")
    private String reversalReason;

    public enum Status { ACTIVE, REVERSED }
}
