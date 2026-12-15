package com.renterp.domain.tenantfinance.entity;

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
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Batch 38 (V45): a deposit refund (CR-15, CR-24, CR-28). Only after the
 * settlement bill is issued; the owner starts it, the tenant approves or
 * rejects it. One pending at a time; an approved refund never changes.
 * What can be refunded is the deposit held plus any unused advance left after
 * the settlement bill; an approved refund takes the advance first.
 */
@Entity
@Table(name = "deposit_refunds")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class DepositRefund extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "membership_id", nullable = false, columnDefinition = "uuid")
    private UUID membershipId;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    @Column(name = "move_out_id", nullable = false, columnDefinition = "uuid")
    private UUID moveOutId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "advance_part", nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal advancePart = BigDecimal.ZERO;

    @Column(name = "deposit_part", nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal depositPart = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Method method;

    @Column(name = "proof_file_id", columnDefinition = "uuid")
    private UUID proofFileId;

    @Column(length = 300)
    private String note;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Status status = Status.PENDING;

    @Column(name = "requested_by", nullable = false, columnDefinition = "uuid")
    private UUID requestedBy;

    @Column(name = "requested_at", nullable = false)
    @Builder.Default
    private Instant requestedAt = Instant.now();

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "reject_reason", length = 300)
    private String rejectReason;

    @Column(name = "reminders_sent", nullable = false)
    @Builder.Default
    private int remindersSent = 0;

    @Column(name = "last_reminder_at")
    private Instant lastReminderAt;

    public enum Method { CASH, BANK, WALLET, OTHER }

    public enum Status { PENDING, APPROVED, REJECTED }
}
