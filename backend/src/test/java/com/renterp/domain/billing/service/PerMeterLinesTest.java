package com.renterp.domain.billing.service;

import com.renterp.domain.billing.dto.BillLineItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Sub-metered electricity shows one bill line per meter. */
class PerMeterLinesTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void oneLinePerMeterWithUnitsAndRate() {
        List<BillLineItem> lines = BillingRunService.perMeterLines(List.of(
                new ElectricityEngine.ElecPart("Sub 1", d("120"), d("12"), d("1440.00"), null),
                new ElectricityEngine.ElecPart("Sub 2", d("30"), d("12"), d("360.00"), "reading pending")),
                d("1800.00"));

        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).getLabel()).isEqualTo("Electricity - Sub 1");
        assertThat(lines.get(0).getType()).isEqualTo("ELECTRICITY");
        assertThat(lines.get(0).getQuantity()).isEqualByComparingTo("120");
        assertThat(lines.get(0).getRate()).isEqualByComparingTo("12");
        assertThat(lines.get(1).getNote()).isEqualTo("reading pending");
    }

    @Test
    void aSharedMeterHasNoUnitCount() {
        List<BillLineItem> lines = BillingRunService.perMeterLines(List.of(
                new ElectricityEngine.ElecPart("Pump", null, d("12"), d("150.00"), "shared: 25 units")),
                d("150.00"));
        assertThat(lines.get(0).getQuantity()).isNull();
        assertThat(lines.get(0).getRate()).isNull();
    }

    @Test
    void fallsBackWhenThePartsDoNotAddUp() {
        assertThat(BillingRunService.perMeterLines(List.of(
                new ElectricityEngine.ElecPart("Sub 1", d("10"), d("12"), d("120.00"), null)), d("125.00"))).isEmpty();
        assertThat(BillingRunService.perMeterLines(null, d("0"))).isEmpty();
        assertThat(BillingRunService.perMeterLines(List.of(), d("0"))).isEmpty();
    }
}
