package com.renterp.domain.tenantfinance.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Advance rent is security for the tenant's last month (V34). It is never used
 * on regular monthly bills. Once the owner has approved the move-out, the bill
 * for the month the tenant leaves is the final bill, and the unused advance
 * pays that month's rent - once. Whatever advance is left is refunded at
 * settlement; if it is not enough, the rest of the rent stays on the bill.
 */
public final class AdvanceRules {

    private AdvanceRules() {
    }

    /** True when the approved move-out date falls inside the billing period. */
    public static boolean isFinalPeriod(String plannedMoveOutBs, String periodStartBs, String periodEndBs) {
        return plannedMoveOutBs != null
                && plannedMoveOutBs.compareTo(periodStartBs) >= 0
                && plannedMoveOutBs.compareTo(periodEndBs) <= 0;
    }

    /** The advance used on the final bill: the final month's rent, at most what is left. */
    public static BigDecimal appliedToFinalRent(BigDecimal finalRent, BigDecimal available) {
        BigDecimal avail = available == null ? BigDecimal.ZERO : available.max(BigDecimal.ZERO);
        BigDecimal rent = finalRent == null ? BigDecimal.ZERO : finalRent.max(BigDecimal.ZERO);
        return rent.min(avail).setScale(2, RoundingMode.HALF_UP);
    }

    /** Advance still unused: received − used on bills − already refunded, never below zero. */
    public static BigDecimal available(BigDecimal received, BigDecimal applied, BigDecimal refunded) {
        return nz(received).subtract(nz(applied)).subtract(nz(refunded)).max(BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);
    }

    /** Line-item note on the final bill. */
    public static String finalBillNote(BigDecimal available, BigDecimal applied, BigDecimal rent) {
        BigDecimal left = nz(available).subtract(nz(applied)).max(BigDecimal.ZERO);
        if (left.signum() > 0) {
            return "last month's rent paid from advance; Rs " + left.stripTrailingZeros().toPlainString()
                    + " advance left, refunded at move-out";
        }
        BigDecimal short_ = nz(rent).subtract(nz(applied)).max(BigDecimal.ZERO);
        if (short_.signum() > 0) {
            return "advance fully used; Rs " + short_.stripTrailingZeros().toPlainString() + " rent still payable";
        }
        return "last month's rent paid from advance";
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
