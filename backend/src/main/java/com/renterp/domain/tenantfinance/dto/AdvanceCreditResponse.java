package com.renterp.domain.tenantfinance.dto;

import com.renterp.domain.tenantfinance.entity.AdvanceCredit;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Batch 41 (CR-44): one advance credit record.
 *
 * @param proofUrl {@code /api/v1/files/{id}/content} of the tenant's receipt, or null
 */
public record AdvanceCreditResponse(UUID id, UUID membershipId, UUID propertyId, String tenantName,
                                    BigDecimal amount, String paidOnBs, String method, String reference, String note,
                                    String proofUrl, boolean recordedByTenant, String status, String rejectReason,
                                    Instant createdAt, Instant decidedAt) {

    public static AdvanceCreditResponse from(AdvanceCredit c, String tenantName) {
        return new AdvanceCreditResponse(c.getId(), c.getMembershipId(), c.getPropertyId(), tenantName,
                c.getAmount(), c.getPaidOnBs(), c.getMethod().name(), c.getReference(), c.getNote(),
                c.getProofFileId() == null ? null : "/api/v1/files/" + c.getProofFileId() + "/content",
                c.isRecordedByTenant(), c.getStatus().name(), c.getRejectReason(), c.getCreatedAt(),
                c.getDecidedAt());
    }

    /**
     * The tenancy's advance credit.
     *
     * @param approved  all approved credit
     * @param used      what bills took (paid bills, the deposit shortfall, refunded at move-out)
     * @param available what the next bill will use
     */
    public record Summary(UUID membershipId, BigDecimal approved, BigDecimal used, BigDecimal available,
                          boolean pending, List<AdvanceCreditResponse> items) {
    }
}
