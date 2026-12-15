package com.renterp.domain.tenantfinance.dto;

import com.renterp.common.validation.BsDate;
import com.renterp.domain.payment.entity.Payment.Method;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

/** Batch 41 (CR-44): advance paid outside a bill (POST /memberships/{id}/advance-credits). */
@Getter
@Setter
public class AdvanceCreditRequest {

    @NotNull(message = "amount is required")
    @Positive(message = "amount must be more than zero")
    @Digits(integer = 8, fraction = 2, message = "amount has too many digits")
    private BigDecimal amount;

    @NotNull(message = "method is required (CASH, BANK, WALLET or OTHER)")
    private Method method;

    @NotBlank(message = "paidOnBs is required")
    @Pattern(regexp = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", message = "paidOnBs must be YYYY-MM-DD (BS)")
    @BsDate
    private String paidOnBs;

    @Size(max = 100)
    private String reference;

    @Size(max = 300)
    private String note;

    /** A tenant's receipt (an upload with purpose PAYMENT_PROOF); optional. */
    private UUID proofFileId;
}
