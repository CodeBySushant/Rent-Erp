package com.renterp.domain.moveout.dto;

import com.renterp.domain.moveout.entity.MoveOut;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A move-out. Batch 38 adds how it started (REQUEST or FORCE_VACATE), its path
 * (A/B/C), the notice shortfall, the rejection, the tenant's cancel request,
 * the settlement bill and the rent and advance credits. The older settlement
 * fields stay for move-outs settled before the rebuild.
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
                              BigDecimal advanceHeld, BigDecimal advanceApplied, BigDecimal advanceRefund,
                              String kind, String path, Integer noticeDays, Integer noticeShortfallDays,
                              String rejectReason, boolean cancelRequested, UUID settlementBillId,
                              String settlementBillStatus, BigDecimal rentCharged, BigDecimal rentCredited,
                              BigDecimal advanceCredited, BigDecimal refundableCredit, UUID replacedBy,
                              boolean tenancyEnded) {

    public static MoveOutResponse of(MoveOut m, String tenantName, String rooms, BigDecimal previewOutstanding,
                                     BigDecimal previewDeposit, BigDecimal previewAdvance,
                                     String settlementBillStatus, boolean tenancyEnded) {
        return new MoveOutResponse(m.getId(), m.getMembershipId(), m.getPropertyId(), m.getStatus().name(),
                m.getNoticeDateBs(), m.getPlannedMoveOutBs(), m.isShortNotice(), m.isRequestedByTenant(),
                m.getReason(), tenantName, rooms, previewOutstanding, previewDeposit,
                m.getMovedOutBs(), m.getOutstandingBefore(), m.getFinalCharges(), m.getFinalChargesNote(),
                m.getDeductions(), m.getDeductionsNote(), m.getDepositHeld(), m.getDepositApplied(),
                m.getRefundAmount(), m.getTenantStillOwes(),
                m.getApprovedAt(), previewAdvance, false,
                m.getAdvanceHeld(), m.getAdvanceApplied(), m.getAdvanceRefund(),
                m.getKind() == null ? MoveOut.Kind.REQUEST.name() : m.getKind().name(),
                m.getPath() == null ? null : m.getPath().name(),
                m.getNoticeDays(), m.getNoticeShortfallDays(), m.getRejectReason(),
                m.getCancelRequestedAt() != null, m.getSettlementBillId(), settlementBillStatus,
                m.getRentCharged(), m.getRentCredited(), m.getAdvanceCredited(), m.getRefundableCredit(),
                m.getReplacedBy(), tenancyEnded);
    }
}
