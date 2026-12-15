package com.renterp.domain.meterreading.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * One meter and where its reading for the current BS month stands.
 *
 * @param thisMonth   NONE (nothing yet), PENDING (submitted, waiting for the
 *                    owner), CONFIRMED, or SKIPPED (batch 36: the owner skipped it;
 *                    its units go into next month's reading)
 * @param canSubmit   for the tenant view: whether the caller may submit it
 * @param reason      why not, when {@code canSubmit} is false
 * @param windowOpensBs  batch 30: first day tenants may submit this period's reading
 * @param windowClosesBs batch 30: the bill date - the last day of this period's readings
 * @param rejectedReason batch 37: while nothing waits, why the owner rejected this period's last reading
 * @param rejectedValue  batch 37: the value that was rejected
 * @param vacant         batch 37 (owner view): no current tenant can read this meter, so the owner reads it
 * @param closesMoveOut  batch 38 (CR-60): the tenant whose Path C move-out this period's reading closes;
 *                       the reading cannot be skipped
 * @param taskStatus     batch 40: the monthly reading task once the bill cycle is open
 *                       (OPEN, LOCKED, DONE or SKIPPED), null before
 * @param olderPendingBs batch 40 (MTR-080): the date of an older reading of this meter still waiting;
 *                       this one can be approved only after it
 */
public record ReadingDueResponse(UUID meterId, UUID propertyId, String label, String serialNumber, String meterType,
                                 String meterPurpose, String responsibility, List<String> rooms,
                                 BigDecimal lastValue, String lastDateBs,
                                 String thisMonth, UUID thisMonthReadingId, BigDecimal thisMonthValue,
                                 String thisMonthPhotoUrl, boolean submittedByTenant,
                                 boolean canSubmit, String reason,
                                 String windowOpensBs, String windowClosesBs,
                                 String rejectedReason, BigDecimal rejectedValue, boolean vacant,
                                 String closesMoveOut, String taskStatus, String olderPendingBs) {
}
