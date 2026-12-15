package com.renterp.domain.moveout.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Batch 38: making the settlement bill (a draft the owner reviews, then
 * confirms). The electricity rate per unit is needed when a meter's units are
 * charged; it defaults to the rate on the property's last monthly bill.
 */
@Getter
@Setter
public class GenerateSettlementRequest {

    @DecimalMin(value = "0.01", message = "Enter a rate more than 0.")
    @Digits(integer = 6, fraction = 4, message = "Enter a valid rate.")
    private BigDecimal electricityRatePerUnit;
}
