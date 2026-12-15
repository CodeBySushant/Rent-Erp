package com.renterp.domain.moveout.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/** Batch 38 (CR-48): an ad hoc charge on the settlement event. */
@Getter
@Setter
public class SettlementChargeRequest {

    @NotBlank(message = "Write what the charge is for.")
    @Size(max = 200, message = "Keep it under 200 characters.")
    private String description;

    @NotNull(message = "Enter the amount.")
    @DecimalMin(value = "0.01", message = "Enter an amount more than 0.")
    @Digits(integer = 8, fraction = 2, message = "Enter a valid amount.")
    private BigDecimal amount;
}
