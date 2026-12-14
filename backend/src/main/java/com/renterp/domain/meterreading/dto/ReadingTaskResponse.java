package com.renterp.domain.meterreading.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Batch 36: one "Update skipped meter reading" task (CR-51), for the owner's
 * and the tenant's Home.
 *
 * @param status        OPEN, LOCKED (a tenant's reading waits for the owner), DONE, EXPIRED or REPLACED
 * @param expiresOnBs   an untouched task expires when the meter's next monthly reading opens
 * @param lastValue     the meter's latest confirmed reading (the old start point)
 * @param readingValue  the submitted reading, while LOCKED
 * @param photoUrl      the tenant's meter photo, while LOCKED
 * @param rejectReason  batch 37: why the owner rejected the last reading (until a new one is sent)
 */
public record ReadingTaskResponse(UUID id, String kind, String status, UUID propertyId, String propertyName,
                                  UUID meterId, String meterLabel, List<String> rooms,
                                  UUID membershipId, String tenantName, String moveInBs, String expiresOnBs,
                                  BigDecimal lastValue, String lastDateBs,
                                  UUID readingId, BigDecimal readingValue, String photoUrl,
                                  String rejectReason) {
}
