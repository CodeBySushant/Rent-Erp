package com.renterp.domain.tenantfinance.dto;

import com.renterp.domain.tenantfinance.entity.DepositRefund;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

/** Batch 38 (CR-24): the owner starts a deposit refund: amount, method, optional proof. */
@Getter
@Setter
public class DepositRefundRequest {

    @NotNull(message = "Enter the amount.")
    @DecimalMin(value = "0.01", message = "Enter an amount more than 0.")
    @Digits(integer = 8, fraction = 2, message = "Enter a valid amount.")
    private BigDecimal amount;

    @NotNull(message = "Choose how it was paid back.")
    private DepositRefund.Method method;

    /** A photo or PDF the owner uploaded (purpose PAYMENT_PROOF), optional. */
    private UUID proofFileId;

    @Size(max = 300, message = "Keep the note under 300 characters.")
    private String note;
}
