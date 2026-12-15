package com.renterp.domain.meterreading.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.property.entity.Property;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Batch 30 / 40 (CR-53): the bill cycle opens a set number of days before the bill date. */
class ReadingWindowGateTest {

    @Test
    void closedUntilTheCycleOpens() {
        String close = "2083-09-01";
        String opens = BsCalendar.addDays(close, -3);
        ReadingDueService.Window early = ReadingDueService.Window.of(BsCalendar.addDays(opens, -1), 1, 3);
        assertThat(early.close()).isEqualTo(close);
        assertThat(early.opens()).isEqualTo(opens);
        assertThat(early.isOpen()).isFalse();
        assertThat(early.notOpenReason()).contains(opens).contains(close);

        assertThat(ReadingDueService.Window.of(opens, 1, 3).notOpenReason()).isNull();
        assertThat(ReadingDueService.Window.of(close, 1, 3).isOpen()).isTrue();
    }

    @Test
    void theOwnersDaysMoveTheOpening() {
        ReadingDueService.Window w = ReadingDueService.Window.of("2083-08-20", 1, 10);
        assertThat(w.opens()).isEqualTo(BsCalendar.addDays("2083-09-01", -10));
    }

    @Test
    void theDayAfterTheBillDateStartsTheNextPeriod() {
        ReadingDueService.Window next = ReadingDueService.Window.of("2083-09-02", 1, 3);
        assertThat(next.openAfter()).isEqualTo("2083-09-01");
        assertThat(next.close()).isEqualTo("2083-10-01");
        assertThat(next.notOpenReason()).isNotNull();
    }

    @Test
    void defaultsAreThreeDaysWithSubMetersAndOneOtherwise() {
        Property metered = mock(Property.class);
        when(metered.getElectricityBillingMode()).thenReturn(Property.ElectricityBillingMode.SUB_METERED);
        assertThat(ReadingDueService.openDaysOf(metered)).isEqualTo(3);
        Property fixed = mock(Property.class);
        assertThat(ReadingDueService.openDaysOf(fixed)).isEqualTo(1);
        Property own = mock(Property.class);
        when(own.getCycleOpenDays()).thenReturn((short) 7);
        assertThat(ReadingDueService.openDaysOf(own)).isEqualTo(7);
    }
}
