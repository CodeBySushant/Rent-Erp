package com.renterp.domain.meterreading.service;

import com.renterp.common.util.BsCalendar;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch 30: tenants submit in the last days before the bill date. */
class ReadingWindowGateTest {

    @Test
    void closedUntilFiveDaysBeforeTheBillDate() {
        String close = "2083-09-01";
        String opens = BsCalendar.addDays(close, -BsCalendar.READING_WINDOW_DAYS);
        ReadingDueService.Window early = ReadingDueService.Window.of(BsCalendar.addDays(opens, -1), 1);
        assertThat(early.close()).isEqualTo(close);
        assertThat(early.opens()).isEqualTo(opens);
        assertThat(early.notOpenReason()).contains(opens).contains(close);

        assertThat(ReadingDueService.Window.of(opens, 1).notOpenReason()).isNull();
        assertThat(ReadingDueService.Window.of(close, 1).notOpenReason()).isNull();
    }

    @Test
    void theDayAfterTheBillDateStartsTheNextPeriod() {
        ReadingDueService.Window next = ReadingDueService.Window.of("2083-09-02", 1);
        assertThat(next.openAfter()).isEqualTo("2083-09-01");
        assertThat(next.close()).isEqualTo("2083-10-01");
        assertThat(next.notOpenReason()).isNotNull();
    }
}
