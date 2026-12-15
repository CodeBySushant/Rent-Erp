package com.renterp.domain.moveout.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A tenant's move-out: notice, the owner's approval, then settlement (V19, V34). */
@Entity
@Table(name = "move_outs")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MoveOut extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "membership_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID membershipId;

    @Column(name = "property_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID propertyId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(name = "requested_by", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID requestedBy;

    @Column(name = "requested_by_tenant", nullable = false, updatable = false)
    private boolean requestedByTenant;

    @Column(name = "notice_date_bs", nullable = false, length = 10, updatable = false)
    private String noticeDateBs;

    @Column(name = "planned_move_out_bs", nullable = false, length = 10)
    private String plannedMoveOutBs;

    @Column(name = "short_notice", nullable = false)
    private boolean shortNotice;

    @Column(length = 500)
    private String reason;

    @Column(name = "moved_out_bs", length = 10)
    private String movedOutBs;

    @Column(name = "outstanding_before", precision = 10, scale = 2)
    private BigDecimal outstandingBefore;

    @Column(name = "final_charges", precision = 10, scale = 2)
    private BigDecimal finalCharges;

    @Column(name = "final_charges_note", length = 500)
    private String finalChargesNote;

    @Column(precision = 10, scale = 2)
    private BigDecimal deductions;

    @Column(name = "deductions_note", length = 500)
    private String deductionsNote;

    @Column(name = "deposit_held", precision = 10, scale = 2)
    private BigDecimal depositHeld;

    @Column(name = "deposit_applied", precision = 10, scale = 2)
    private BigDecimal depositApplied;

    @Column(name = "refund_amount", precision = 10, scale = 2)
    private BigDecimal refundAmount;

    @Column(name = "tenant_still_owes", precision = 10, scale = 2)
    private BigDecimal tenantStillOwes;

    @Column(name = "settled_by", columnDefinition = "uuid")
    private UUID settledBy;

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    // V34: the owner's approval, and the advance at settlement.
    @Column(name = "approved_by", columnDefinition = "uuid")
    private UUID approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "advance_held", precision = 10, scale = 2)
    private BigDecimal advanceHeld;

    @Column(name = "advance_applied", precision = 10, scale = 2)
    private BigDecimal advanceApplied;

    @Column(name = "advance_refund", precision = 10, scale = 2)
    private BigDecimal advanceRefund;

    // ── Batch 38 (V45): move-out rebuild ─────────────────────────────────────

    /** REQUEST: the tenant asked (or an owner-approved vacate request). FORCE_VACATE: the owner started it (CR-47). */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Kind kind = Kind.REQUEST;

    /** A, B or C (CR-22/27, CR-47), set when the move-out is approved. */
    @Enumerated(EnumType.STRING)
    @Column(length = 1, columnDefinition = "varchar(1)")
    private Path path;

    /** The property's notice period when the move-out was asked, and how many days short it was. */
    @Column(name = "notice_days")
    private Integer noticeDays;

    @Column(name = "notice_shortfall_days")
    private Integer noticeShortfallDays;

    @Column(name = "reject_reason", length = 300)
    private String rejectReason;

    @Column(name = "rejected_by", columnDefinition = "uuid")
    private UUID rejectedBy;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    /** When the tenancy was ended on the vacate date. */
    @Column(name = "vacated_at")
    private Instant vacatedAt;

    /** The tenant changed their mind and asked to cancel; the owner decides. */
    @Column(name = "cancel_requested_at")
    private Instant cancelRequestedAt;

    /** The Force Vacate that replaced this one before its settlement was generated. */
    @Column(name = "replaced_by", columnDefinition = "uuid")
    private UUID replacedBy;

    /** The draft or issued settlement bill. */
    @Column(name = "settlement_bill_id", columnDefinition = "uuid")
    private UUID settlementBillId;

    /** Rent charged for unbilled days up to the vacate date, and unused prepaid rent credited (CR-13). */
    @Column(name = "rent_charged", precision = 10, scale = 2)
    private BigDecimal rentCharged;

    @Column(name = "rent_credited", precision = 10, scale = 2)
    private BigDecimal rentCredited;

    /** Unused advance put on the settlement bill as a credit. */
    @Column(name = "advance_credited", precision = 10, scale = 2)
    private BigDecimal advanceCredited;

    /** Rent credit larger than everything the settlement bill charges: refunded with the deposit. */
    @Column(name = "refundable_credit", precision = 10, scale = 2)
    private BigDecimal refundableCredit;

    public enum Kind { REQUEST, FORCE_VACATE }

    /**
     * A: the vacate date is before the current cycle end - the settlement event
     * opens now. B: after it and not a listed cycle end - the settlement opens
     * once the normal bill of the vacate month is issued. C: a listed cycle end
     * - the usual monthly reading closes it.
     */
    public enum Path { A, B, C }

    /**
     * NOTICE_GIVEN: the tenant asked, waiting for the owner. APPROVED: agreed,
     * waiting for the vacate date. VACATED: the tenancy ended on the vacate
     * date, settlement bill not issued yet. SETTLED: the settlement bill was
     * issued (deposit refunds can start). REJECTED / CANCELLED / REPLACED: closed.
     */
    public enum Status {
        NOTICE_GIVEN, APPROVED, VACATED, SETTLED, REJECTED, CANCELLED, REPLACED;

        public boolean isOpen() {
            return this == NOTICE_GIVEN || this == APPROVED || this == VACATED;
        }
    }

    public static final java.util.List<Status> OPEN =
            java.util.List.of(Status.NOTICE_GIVEN, Status.APPROVED, Status.VACATED);
}
