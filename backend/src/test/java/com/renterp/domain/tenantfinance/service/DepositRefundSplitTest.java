package com.renterp.domain.tenantfinance.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch 38: an approved refund takes the unused advance first, then rent credit, then the deposit. */
class DepositRefundSplitTest {

    private static BigDecimal[] split(String amount, String deposit, String advance, String credit) {
        return DepositRefundService.split(new BigDecimal(amount), new DepositRefundService.Left(
                new BigDecimal(deposit), new BigDecimal(advance), new BigDecimal(credit), BigDecimal.ZERO));
    }

    @Test
    void advanceFirstThenCreditThenDeposit() {
        BigDecimal[] parts = split("12000", "15000", "3000", "1000");
        assertThat(parts[0]).isEqualByComparingTo("3000");
        assertThat(parts[1]).isEqualByComparingTo("1000");
        assertThat(parts[2]).isEqualByComparingTo("8000");
    }

    @Test
    void onlyDeposit() {
        BigDecimal[] parts = split("5000", "15000", "0", "0");
        assertThat(parts[0]).isEqualByComparingTo("0");
        assertThat(parts[1]).isEqualByComparingTo("0");
        assertThat(parts[2]).isEqualByComparingTo("5000");
    }

    @Test
    void leftIsTheSumOfTheParts() {
        assertThat(new DepositRefundService.Left(new BigDecimal("15000"), new BigDecimal("3000"),
                new BigDecimal("1000"), BigDecimal.ZERO).total()).isEqualByComparingTo("19000");
    }
}
