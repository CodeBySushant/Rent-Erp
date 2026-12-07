package com.renterp.domain.identity.dto;

import java.time.Instant;
import java.util.UUID;

/** Batch 33: a re-verification request for a developer / admin dashboard. */
public record AdminReverificationResponse(UUID id, UUID userId, String userName, String userPhone, String side,
                                          String status, String reason, Instant requestedAt, Instant decidedAt,
                                          UUID decidedBy, String decisionNote, Instant completedAt) {
}
