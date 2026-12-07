package com.renterp.domain.payment.dto;

import com.renterp.domain.payment.entity.Payment;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A payment and, after any change, the bill's new state.
 *
 * <p>Batch 31: {@code replacesPaymentId} - this receipt was sent again after the
 * owner rejected that one; {@code replacedByPaymentId} - this rejected receipt
 * has been sent again (the new one is the one to review);
 * {@code previousRejectionReason} - why the replaced receipt was rejected.
 * {@code proofContentType} / {@code proofFileName} let the app show a photo or
 * a PDF; {@code billingMonthBs} / {@code tenantName} are filled in lists.
 *
 * <p>Batch 32: {@code appliedBillId} / {@code appliedMonthBs} - the bill the money
 * went to, when the receipt's own bill had been carried forward to it.
 */
public record PaymentResponse(UUID id, UUID billId, UUID membershipId, UUID propertyId, BigDecimal amount,
                              String method, String source, String status, String paidAtBs, String reference,
                              String note, UUID proofFileId, String proofUrl, String rejectionReason,
                              Instant decidedAt, Instant createdAt, BillState bill,
                              UUID replacesPaymentId, UUID replacedByPaymentId, String previousRejectionReason,
                              String proofContentType, String proofFileName,
                              String billingMonthBs, String tenantName,
                              UUID appliedBillId, String appliedMonthBs) {

    /** The bill after the payment (null in list responses). */
    public record BillState(BigDecimal totalDue, BigDecimal amountPaid, BigDecimal balanceDue, String paymentStatus) {
    }

    /** Details looked up beside the payment row; any may be null. */
    public record Extra(UUID replacedByPaymentId, String previousRejectionReason, String proofContentType,
                        String proofFileName, String billingMonthBs, String tenantName, String appliedMonthBs) {
        public static final Extra NONE = new Extra(null, null, null, null, null, null, null);
    }

    public static PaymentResponse from(Payment p, BillState bill) {
        return from(p, bill, Extra.NONE);
    }

    public static PaymentResponse from(Payment p, BillState bill, Extra x) {
        return new PaymentResponse(p.getId(), p.getBillId(), p.getMembershipId(), p.getPropertyId(), p.getAmount(),
                p.getMethod().name(), p.getSource().name(), p.getStatus().name(), p.getPaidAtBs(), p.getReference(),
                p.getNote(), p.getProofFileId(),
                p.getProofFileId() == null ? null : "/api/v1/files/" + p.getProofFileId() + "/content",
                p.getRejectionReason(), p.getDecidedAt(), p.getCreatedAt(), bill,
                p.getReplacesPaymentId(), x.replacedByPaymentId(), x.previousRejectionReason(),
                x.proofContentType(), x.proofFileName(), x.billingMonthBs(), x.tenantName(),
                p.getAppliedBillId(), x.appliedMonthBs());
    }
}
