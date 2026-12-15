package com.renterp.domain.tenancy.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Batch 39: a room change and its move-day readings (the room-change card, CR-54). */
public record RoomChangeResponse(UUID id, UUID membershipId, String effectiveBs, List<RoomRef> removed,
                                 List<RoomRef> added, List<RoomRef> kept, BigDecimal oldRent, BigDecimal newRent,
                                 BigDecimal rentAdjustment, String tasksOpenOnBs, List<MeterLine> meters,
                                 UUID endedAssignmentId, UUID newAssignmentId) {

    public record RoomRef(UUID id, String name) {
    }

    /**
     * A meter whose link changes for the tenant. taskStatus: WAITING (opens
     * later), OPEN, LOCKED (sent, waiting for approval), DONE, EXPIRED (split
     * by days, CR-63) or REPLACED.
     */
    public record MeterLine(UUID meterId, String label, String direction, UUID taskId, String taskStatus,
                            BigDecimal readingValue, String readingDateBs) {
    }
}
