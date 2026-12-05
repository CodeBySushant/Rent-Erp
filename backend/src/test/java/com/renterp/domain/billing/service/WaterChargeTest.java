package com.renterp.domain.billing.service;

import com.renterp.domain.charge.entity.ChargeTemplate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch 27: the saved water charge is recognised so water is billed once. */
class WaterChargeTest {

    private static ChargeTemplate named(String name) {
        ChargeTemplate c = new ChargeTemplate();
        c.setName(name);
        return c;
    }

    @Test
    void wizardWaterChargeIsWater() {
        assertThat(BillingRunService.isWaterCharge(named("Water Charge"))).isTrue();
        assertThat(BillingRunService.isWaterCharge(named("  water charge "))).isTrue();
        assertThat(BillingRunService.isWaterCharge(named("Water"))).isTrue();
    }

    @Test
    void otherChargesAreNotWater() {
        assertThat(BillingRunService.isWaterCharge(named("Garbage"))).isFalse();
        assertThat(BillingRunService.isWaterCharge(named("Water tank cleaning"))).isFalse();
        assertThat(BillingRunService.isWaterCharge(named(null))).isFalse();
    }
}
