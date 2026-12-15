package com.renterp.domain.meterreading.dto;

/**
 * Batch 40 (CR-53): the property's current bill cycle.
 *
 * @param opensBs     the day the cycle opens (readings and one-off charges from here)
 * @param closeBs     the bill date, the last day of the cycle
 * @param open        whether the cycle is open today
 * @param openDays    how many days before the bill date it opens
 * @param openDaysDefault true while the property uses the default (3 days with sub-meters, else 1)
 */
public record BillingCycleResponse(String opensBs, String closeBs, boolean open, int openDays,
                                   boolean openDaysDefault) {
}
