package com.renterp.domain.identity.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * What the app needs to know about the caller's identity. {@code status} is
 * NOT_SUBMITTED, SUBMITTED (owner: stored) or - for tenants, whose
 * submissions are reviewed - PENDING, APPROVED, REJECTED, FLAGGED.
 * The ID number is masked; the full number is only in the admin view.
 *
 * <p>Batch 33: {@code reverification} - the owner's latest request to replace
 * their documents (PENDING, APPROVED, REJECTED, COMPLETED), or null;
 * {@code canUpdate} - the documents may be (re)submitted now: nothing is
 * stored yet, or a re-verification request was approved.
 */
public record IdentityResponse(
        boolean submitted,
        String kind,
        String status,
        String idType,
        String idNumberMasked,
        UUID idFrontFileId,
        UUID idBackFileId,
        UUID selfieFileId,
        Instant submittedAt,
        String rejectionReason,
        Reverification reverification,
        boolean canUpdate) {

    /** Batch 33: a request to replace verified documents. */
    public record Reverification(UUID id, String status, String reason, Instant requestedAt,
                                 Instant decidedAt, String decisionNote) {
    }

    public static IdentityResponse none(String kind) {
        return new IdentityResponse(false, kind, "NOT_SUBMITTED", null, null, null, null, null, null, null,
                null, true);
    }

    /** "12-34-56789" -> "*******789": enough to recognise, not enough to misuse. */
    public static String mask(String idNumber) {
        if (idNumber == null || idNumber.isBlank()) return null;
        String s = idNumber.trim();
        int keep = Math.min(3, s.length() / 2);
        return "*".repeat(s.length() - keep) + s.substring(s.length() - keep);
    }
}
