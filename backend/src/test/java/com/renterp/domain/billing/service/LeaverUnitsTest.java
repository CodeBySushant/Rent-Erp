package com.renterp.domain.billing.service;

import com.renterp.domain.moveout.entity.MoveOutMeter;
import com.renterp.domain.moveout.entity.MoveOutMeter.Mode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Batch 38: the monthly run never bills the stayers for a leaver's part
 * (CR-49, CR-61, MR-010). Window (2083-03-31, 2083-04-31], 31 days.
 */
class LeaverUnitsTest {

    private static final String FROM = "2083-03-31";
    private static final String TO = "2083-04-31";
    private final UUID stayer = UUID.randomUUID();

    private MoveOutMeter row(Mode mode, String toBs, String units) {
        return MoveOutMeter.builder().mode(mode).fromBs(FROM).toBs(toBs)
                .units(units == null ? null : new BigDecimal(units)).build();
    }

    private BigDecimal stayers(String units, MoveOutMeter... rows) {
        ElectricityEngine.MemberInfo mi = new ElectricityEngine.MemberInfo(stayer, "2083-01-01", 0, 29, 30,
                BigDecimal.ONE, 1, Set.of());
        return ElectricityEngine.stayersUnits(new BigDecimal(units), List.of(rows), FROM, TO, Set.of(stayer),
                Map.of(stayer, mi));
    }

    @Test
    void aClosingReadingTakesTheLeaversUnitsOff() {
        assertThat(stayers("195", row(Mode.READING, "2083-04-11", "31.40"))).isEqualByComparingTo("163.60");
    }

    @Test
    void anEstimateIsFinalAndCapsTheStayers() {
        // 195 units; the leaver's estimate 54: the stayer pays at most 141 (O4).
        assertThat(stayers("195", row(Mode.ESTIMATE, "2083-04-11", "54"))).isEqualByComparingTo("141");
    }

    @Test
    void aLowEstimateStillLeavesTheStayersOnlyTheirDayShare() {
        // Estimate 5 of 310: 305 left, but the stayer's day share is 310 x 31 / (31 + 11).
        BigDecimal dayShare = new BigDecimal("310").multiply(BigDecimal.valueOf(31))
                .divide(BigDecimal.valueOf(42), 2, java.math.RoundingMode.HALF_UP);
        assertThat(stayers("310", row(Mode.ESTIMATE, "2083-04-11", "5"))).isEqualByComparingTo(dayShare);
    }

    @Test
    void proceedWithoutReadingBillsTheLeaversDayShareToNobody() {
        // Leaver 11 days, stayer 31 days: 195 x 11 / 42 goes to nobody.
        BigDecimal writeOff = new BigDecimal("195").multiply(BigDecimal.valueOf(11))
                .divide(BigDecimal.valueOf(42), 2, java.math.RoundingMode.HALF_UP);
        assertThat(stayers("195", row(Mode.PROCEED_WITHOUT, "2083-04-11", null)))
                .isEqualByComparingTo(new BigDecimal("195").subtract(writeOff));
    }

    @Test
    void neverBelowZero() {
        assertThat(stayers("10", row(Mode.READING, "2083-04-11", "40"))).isEqualByComparingTo("0");
    }
}
