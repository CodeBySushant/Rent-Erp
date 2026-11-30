package com.renterp.domain.tenantfinance.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/** Advance = last month's rent (V34). */
class AdvanceRulesTest {

    private static BigDecimal rs(String v) {
        return new BigDecimal(v);
    }

    @Test
    void finalPeriodOnlyWhenMoveOutDateIsInsideThePeriod() {
        assertTrue(AdvanceRules.isFinalPeriod("2083-06-15", "2083-06-01", "2083-06-31"));
        assertTrue(AdvanceRules.isFinalPeriod("2083-06-01", "2083-06-01", "2083-06-31"));
        assertTrue(AdvanceRules.isFinalPeriod("2083-06-31", "2083-06-01", "2083-06-31"));
        assertFalse(AdvanceRules.isFinalPeriod("2083-07-05", "2083-06-01", "2083-06-31"));
        assertFalse(AdvanceRules.isFinalPeriod("2083-05-30", "2083-06-01", "2083-06-31"));
        assertFalse(AdvanceRules.isFinalPeriod(null, "2083-06-01", "2083-06-31"));
    }

    @Test
    void advanceLargerThanRentPaysTheRentAndLeavesARefund() {
        BigDecimal applied = AdvanceRules.appliedToFinalRent(rs("10000"), rs("15000"));
        assertEquals(rs("10000.00"), applied);
        assertEquals(rs("5000.00"), AdvanceRules.available(rs("15000"), applied, BigDecimal.ZERO));
        assertTrue(AdvanceRules.finalBillNote(rs("15000"), applied, rs("10000")).contains("Rs 5000 advance left"));
    }

    @Test
    void advanceSmallerThanRentLeavesTheRestPayable() {
        BigDecimal applied = AdvanceRules.appliedToFinalRent(rs("10000"), rs("6000"));
        assertEquals(rs("6000.00"), applied);
        assertEquals(rs("0.00"), AdvanceRules.available(rs("6000"), applied, BigDecimal.ZERO));
        assertTrue(AdvanceRules.finalBillNote(rs("6000"), applied, rs("10000")).contains("Rs 4000 rent still payable"));
    }

    @Test
    void proratedFinalRentUsesOnlyWhatIsDue() {
        // Leaves on day 15 of 31: rent 4839 of 10000; the rest of the advance is refunded.
        BigDecimal applied = AdvanceRules.appliedToFinalRent(rs("4839.00"), rs("10000"));
        assertEquals(rs("4839.00"), applied);
        assertEquals(rs("5161.00"), AdvanceRules.available(rs("10000"), applied, BigDecimal.ZERO));
    }

    @Test
    void noAdvanceMeansNothingApplied() {
        assertEquals(rs("0.00"), AdvanceRules.appliedToFinalRent(rs("10000"), BigDecimal.ZERO));
        assertEquals(rs("0.00"), AdvanceRules.appliedToFinalRent(rs("10000"), null));
        assertEquals(rs("0.00"), AdvanceRules.appliedToFinalRent(rs("10000"), rs("-50")));
    }

    @Test
    void oldBillsThatAlreadyUsedAdvanceReduceWhatIsLeft() {
        // Rs 20000 received, Rs 10000 used on an earlier monthly bill (old rule): Rs 10000 left.
        assertEquals(rs("10000.00"), AdvanceRules.available(rs("20000"), rs("10000"), BigDecimal.ZERO));
        // After the final bill and the refund nothing is left - it is never used twice.
        assertEquals(rs("0.00"), AdvanceRules.available(rs("20000"), rs("20000"), BigDecimal.ZERO));
        assertEquals(rs("0.00"), AdvanceRules.available(rs("20000"), rs("15000"), rs("5000")));
    }
}
