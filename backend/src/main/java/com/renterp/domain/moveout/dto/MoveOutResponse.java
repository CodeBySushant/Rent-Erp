package com.renterp.domain.moveout.dto;

import com.renterp.domain.moveout.entity.MoveOut;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A move-out and its money. Before settlement {@code preview*} shows what
 * settling today would do (outstanding bills, deposit held, advance still
 * unused) and whether the final bill has been made; after it the recorded
 * settlement fields are filled.
 */
public record MoveOutResponse(UUID id, UUID membershipId, UUID propertyId, String status, String noticeDateBs,
                              String plannedMoveOutBs, boolean shortNotice, boolean requestedByTenant, String reason,
                              String tenantName, String rooms,
                              BigDecimal previewOutstanding, BigDecimal previewDeposit,
                              String movedOutBs, BigDecimal outstandingBefore, BigDecimal finalCharges,
                              String finalChargesNote, BigDecimal deductions, String deductionsNote,
                              BigDecimal depositHeld, BigDecimal depositApplied, BigDecimal refundAmount,
                              BigDecimal tenantStillOwes,
                              Instant approvedAt, BigDecimal previewAdvance, boolean finalBillMade,
                              BigDecimal advanceHeld, BigDecimal advanceApplied, BigDecimal advanceRefund) {

    public static MoveOutResponse of(MoveOut m, String tenantName, String rooms,
                                     BigDecimal previewOutstanding, BigDecimal previewDeposit,
                                     BigDecimal previewAdvance, boolean finalBillMade) {
        return new MoveOutResponse(m.getId(), m.getMembershipId(), m.getPropertyId(), m.getStatus().name(),
                m.getNoticeDateBs(), m.getPlannedMoveOutBs(), m.isShortNotice(), m.isRequestedByTenant(),
                m.getReason(), tenantName, rooms, previewOutstanding, previewDeposit,
                m.getMovedOutBs(), m.getOutstandingBefore(), m.getFinalCharges(), m.getFinalChargesNote(),
                m.getDeductions(), m.getDeductionsNote(), m.getDepositHeld(), m.getDepositApplied(),
                m.getRefundAmount(), m.getTenantStillOwes(),
                m.getApprovedAt(), previewAdvance, finalBillMade,
                m.getAdvanceHeld(), m.getAdvanceApplied(), m.getAdvanceRefund());
    }
}
