package com.renterp.domain.tenantfinance.entity;

import com.renterp.common.entity.BaseAuditEntity;
import com.renterp.domain.payment.entity.Payment;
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
 * Batch 41 (V48, CR-44): money paid ahead, outside a bill. A tenant records it
 * and the owner approves or rejects it; an owner's own record is approved at
 * once. Approved credit goes on the next bill generated: the deposit shortfall
 * first (CR-15), then the bill. What is left carries forward and, at move-out,
 * is refunded with the deposit.
 */
@Entity
@Table(name = "advance_credits")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class AdvanceCredit extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "membership_id", nullable = false, columnDefinition = "uuid")
    private UUID membershipId;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "paid_on_bs", nullable = false, length = 10)
    private String paidOnBs;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Payment.Method method;

    @Column(length = 100)
    private String reference;

    @Column(length = 300)
    private String note;

    @Column(name = "proof_file_id", columnDefinition = "uuid")
    private UUID proofFileId;

    @Column(name = "recorded_by_tenant", nullable = false)
    private boolean recordedByTenant;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    @Builder.Default
    private Status status = Status.PENDING;

    @Column(name = "submitted_by", columnDefinition = "uuid")
    private UUID submittedBy;

    @Column(name = "decided_by", columnDefinition = "uuid")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "reject_reason", length = 300)
    private String rejectReason;

    public enum Status { PENDING, APPROVED, REJECTED, CANCELLED }
}
