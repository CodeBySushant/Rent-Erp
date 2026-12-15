package com.renterp.domain.tenantfinance.dto;

import com.renterp.domain.tenantfinance.entity.DepositRefund;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Batch 38: a tenancy's deposit refunds and what is left to refund.
 *
 * @param canStart     the owner can start a refund now (settlement bill issued,
 *                     something left, none pending)
 * @param blockedReason when not, why
 */
public record DepositRefundResponse(UUID membershipId, BigDecimal depositHeld, BigDecimal advanceLeft,
                                    BigDecimal creditLeft, BigDecimal refundable, BigDecimal refunded,
                                    boolean canStart, String blockedReason, List<Item> refunds) {

    public record Item(UUID id, BigDecimal amount, String method, String proofUrl, String note, String status,
                       Instant requestedAt, Instant decidedAt, String rejectReason,
                       BigDecimal advancePart, BigDecimal depositPart) {

        public static Item from(DepositRefund r) {
            return new Item(r.getId(), r.getAmount(), r.getMethod().name(),
                    r.getProofFileId() == null ? null : "/api/v1/files/" + r.getProofFileId() + "/content",
                    r.getNote(), r.getStatus().name(), r.getRequestedAt(), r.getDecidedAt(), r.getRejectReason(),
                    r.getAdvancePart(), r.getDepositPart());
        }
    }
}
