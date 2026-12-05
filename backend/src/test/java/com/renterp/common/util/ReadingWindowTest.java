package com.renterp.common.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch 30: every day is in exactly one reading period, ending on the bill date. */
class ReadingWindowTest {

    @Test
    void billingDayOneMangsirRunsToPoushFirst() {
        // Billing day 1: Mangsir's readings close on Poush 1.
        assertThat(BsCalendar.readingCloseFor("2083-08-01", 1)).isEqualTo("2083-09-01");
        assertThat(BsCalendar.readingOpenAfterFor("2083-08-01", 1)).isEqualTo("2083-08-01");
    }

    @Test
    void theBillDateItselfBelongsToTheMonthJustEnded() {
        assertThat(BsCalendar.readingWindowOf("2083-09-01", 1)).containsExactly("2083-08-01", "2083-09-01");
        assertThat(BsCalendar.readingWindowOf("2083-09-02", 1)).containsExactly("2083-09-01", "2083-10-01");
        assertThat(BsCalendar.readingWindowOf("2083-08-20", 1)).containsExactly("2083-08-01", "2083-09-01");
    }

    @Test
    void crossesTheYearAndClampsTheDay() {
        assertThat(BsCalendar.readingCloseFor("2083-12-01", 1)).isEqualTo("2084-01-01");
        assertThat(BsCalendar.readingWindowOf("2084-01-01", 1)).containsExactly("2083-12-01", "2084-01-01");
        // Billing day 32 is clamped to each month's last day.
        String close = BsCalendar.readingCloseFor("2083-08-01", 32);
        assertThat(close).startsWith("2083-09-");
        assertThat(BsCalendar.readingWindowOf(close, 32)[1]).isEqualTo(close);
    }

    @Test
    void middleOfMonthBillingDay() {
        assertThat(BsCalendar.readingWindowOf("2083-08-10", 15)).containsExactly("2083-07-15", "2083-08-15");
        assertThat(BsCalendar.readingWindowOf("2083-08-16", 15)).containsExactly("2083-08-15", "2083-09-15");
    }
}
