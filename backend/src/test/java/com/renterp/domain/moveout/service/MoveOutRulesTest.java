package com.renterp.domain.moveout.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.moveout.entity.MoveOut.Path;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch 38: the move-out date rules (CR-22/27, CR-47, CR-13, CR-28). */
class MoveOutRulesTest {

    private static final String TODAY = "2083-08-10";

    @Test
    void theNextFourCycleEndsAreBsMonthEnds() {
        List<String> ends = MoveOutRules.listedCycleEnds(TODAY);
        assertThat(ends).hasSize(4);
        assertThat(ends.get(0)).isEqualTo(BsCalendar.monthEnd(TODAY));
        for (int i = 1; i < 4; i++) {
            assertThat(BsCalendar.daysBetween(ends.get(i - 1), ends.get(i))).isBetween(29L, 32L);
            assertThat(ends.get(i)).isEqualTo(BsCalendar.monthEnd(ends.get(i)));
        }
    }

    @Test
    void beforeTheCurrentCycleEndIsPathA_aPastDateToo() {
        assertThat(MoveOutRules.classify("2083-08-20", TODAY)).isEqualTo(Path.A);
        assertThat(MoveOutRules.classify(TODAY, TODAY)).isEqualTo(Path.A);
        assertThat(MoveOutRules.classify("2083-08-01", TODAY)).isEqualTo(Path.A);
        assertThat(MoveOutRules.classify("2083-06-15", TODAY)).isEqualTo(Path.A);
    }

    @Test
    void aListedCycleEndIsPathC() {
        for (String end : MoveOutRules.listedCycleEnds(TODAY)) {
            assertThat(MoveOutRules.classify(end, TODAY)).isEqualTo(Path.C);
        }
    }

    @Test
    void anyOtherLaterDateIsPathB() {
        String nextMonthMiddle = BsCalendar.addDays(BsCalendar.monthEnd(TODAY), 15);
        assertThat(MoveOutRules.classify(nextMonthMiddle, TODAY)).isEqualTo(Path.B);
        // A cycle end after the four listed ones follows the Path B rule.
        String fifthEnd = BsCalendar.monthEnd(BsCalendar.addDays(MoveOutRules.listedCycleEnds(TODAY).get(3), 1));
        assertThat(MoveOutRules.classify(fifthEnd, TODAY)).isEqualTo(Path.B);
    }

    @Test
    void noticeShortfallIsShown() {
        assertThat(MoveOutRules.noticeShortfall(TODAY, BsCalendar.addDays(TODAY, 10), 30)).isEqualTo(20);
        assertThat(MoveOutRules.noticeShortfall(TODAY, BsCalendar.addDays(TODAY, 45), 30)).isZero();
        assertThat(MoveOutRules.noticeShortfall(TODAY, "2083-08-01", 30)).isEqualTo(30);
    }

    @Test
    void pathA_afterTheMonthsBill_creditsUnusedPrepaidDays() {
        String start = "2083-08-01";
        String end = BsCalendar.monthEnd(start);
        int days = (int) BsCalendar.inclusiveDays(start, end);
        List<MoveOutRules.RentLine> lines = MoveOutRules.rent(
                List.of(new MoveOutRules.BilledRent("2083-08", start, end, new BigDecimal("10000"))),
                "2083-01-01", "2083-08-10", new BigDecimal("10000"));
        assertThat(lines).hasSize(1);
        MoveOutRules.RentLine credit = lines.get(0);
        assertThat(credit.credit()).isTrue();
        assertThat(credit.days()).isEqualTo(days - 10);
        assertThat(credit.amount()).isEqualByComparingTo(
                new BigDecimal("10000").multiply(BigDecimal.valueOf(days - 10))
                        .divide(BigDecimal.valueOf(days), 2, java.math.RoundingMode.HALF_UP));
    }

    @Test
    void pathA_beforeTheMonthsBill_chargesTheUnbilledDays() {
        String julyStart = "2083-07-01";
        String julyEnd = BsCalendar.monthEnd(julyStart);
        List<MoveOutRules.RentLine> lines = MoveOutRules.rent(
                List.of(new MoveOutRules.BilledRent("2083-07", julyStart, julyEnd, new BigDecimal("10000"))),
                "2083-01-01", "2083-08-10", new BigDecimal("10000"));
        assertThat(lines).hasSize(1);
        MoveOutRules.RentLine charge = lines.get(0);
        assertThat(charge.credit()).isFalse();
        assertThat(charge.monthBs()).isEqualTo("2083-08");
        assertThat(charge.days()).isEqualTo(10);
    }

    @Test
    void pathC_atTheCycleEnd_nothingToChargeOrCredit() {
        String start = "2083-08-01";
        String end = BsCalendar.monthEnd(start);
        List<MoveOutRules.RentLine> lines = MoveOutRules.rent(
                List.of(new MoveOutRules.BilledRent("2083-08", start, end, new BigDecimal("10000"))),
                "2083-01-01", end, new BigDecimal("10000"));
        assertThat(lines).isEmpty();
    }

    @Test
    void neverBilled_chargesFromTheStart_monthByMonth() {
        List<MoveOutRules.RentLine> lines = MoveOutRules.rent(List.of(), "2083-07-20", "2083-08-05",
                new BigDecimal("9000"));
        assertThat(lines).extracting(MoveOutRules.RentLine::monthBs).containsExactly("2083-07", "2083-08");
        assertThat(lines.get(1).days()).isEqualTo(5);
        assertThat(lines).noneMatch(MoveOutRules.RentLine::credit);
    }

    @Test
    void pastForceVacate_creditsEveryLaterBilledMonth() {
        String aug = "2083-08-01";
        String sep = BsCalendar.addDays(BsCalendar.monthEnd(aug), 1);
        List<MoveOutRules.RentLine> lines = MoveOutRules.rent(List.of(
                        new MoveOutRules.BilledRent("2083-08", aug, BsCalendar.monthEnd(aug), new BigDecimal("8000")),
                        new MoveOutRules.BilledRent("2083-09", sep, BsCalendar.monthEnd(sep), new BigDecimal("8000"))),
                "2083-01-01", "2083-08-20", new BigDecimal("8000"));
        assertThat(lines).allMatch(MoveOutRules.RentLine::credit);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1).amount()).isEqualByComparingTo("8000");
    }

    @Test
    void refundRemindersAfter1_3_7DaysThenWeekly() {
        assertThat(MoveOutRules.reminderDay(1)).isEqualTo(1);
        assertThat(MoveOutRules.reminderDay(2)).isEqualTo(3);
        assertThat(MoveOutRules.reminderDay(3)).isEqualTo(7);
        assertThat(MoveOutRules.reminderDay(4)).isEqualTo(14);
        assertThat(MoveOutRules.reminderDay(5)).isEqualTo(21);
        assertThat(MoveOutRules.reminderDue(0, 0)).isFalse();
        assertThat(MoveOutRules.reminderDue(0, 1)).isTrue();
        assertThat(MoveOutRules.reminderDue(1, 2)).isFalse();
        assertThat(MoveOutRules.reminderDue(1, 3)).isTrue();
        assertThat(MoveOutRules.reminderDue(3, 13)).isFalse();
        assertThat(MoveOutRules.reminderDue(3, 14)).isTrue();
    }
}
