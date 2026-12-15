package com.renterp.domain.billing.service;

import com.renterp.domain.property.entity.Property;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch 41 (CR-32): gentle reminders when there is no late fee. */
class UnpaidReminderJobTest {

    @Test
    void remindsThreeAndSevenDaysAfterThenWeekly() {
        String sent = "2083-08-01";
        assertThat(UnpaidReminderJob.dueToday(sent, "2083-08-03")).isFalse();
        assertThat(UnpaidReminderJob.dueToday(sent, "2083-08-04")).isTrue();
        assertThat(UnpaidReminderJob.dueToday(sent, "2083-08-08")).isTrue();
        assertThat(UnpaidReminderJob.dueToday(sent, "2083-08-10")).isFalse();
        assertThat(UnpaidReminderJob.dueToday(sent, "2083-08-15")).isTrue();
        assertThat(UnpaidReminderJob.dueToday(sent, "2083-08-22")).isTrue();
        assertThat(UnpaidReminderJob.dueToday(null, "2083-08-22")).isFalse();
    }

    @Test
    void onlyPropertiesWithNoLateFee() {
        Property none = Property.builder().penaltyType(Property.PenaltyType.NONE).build();
        Property fee = Property.builder().penaltyType(Property.PenaltyType.FIXED)
                .penaltyAmount(new BigDecimal("200")).build();
        Property typeNoAmount = Property.builder().penaltyType(Property.PenaltyType.FIXED).build();
        assertThat(UnpaidReminderJob.noLateFee(none)).isTrue();
        assertThat(UnpaidReminderJob.noLateFee(fee)).isFalse();
        assertThat(UnpaidReminderJob.noLateFee(typeNoAmount)).isTrue();
        assertThat(UnpaidReminderJob.noLateFee(null)).isFalse();
    }
}
