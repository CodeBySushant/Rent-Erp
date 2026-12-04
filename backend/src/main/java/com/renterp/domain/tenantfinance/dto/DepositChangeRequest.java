package com.renterp.domain.tenantfinance.dto;

import com.renterp.common.validation.BsDate;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * One deposit change from the Deposit screen.
 * <ul>
 *   <li>POST deposit-payments: {@code amount} received now (more than 0), {@code dateBs}, optional note.</li>
 *   <li>POST deposit-correction: {@code amount} is the right collected total; {@code note} (the reason) is required.</li>
 *   <li>PUT deposit-agreed: {@code amount} is the new agreed deposit.</li>
 * </ul>
 */
@Getter
@Setter
public class DepositChangeRequest {

    @NotNull(message = "Enter the amount")
    @DecimalMin(value = "0.00", message = "The amount cannot be negative")
    @Digits(integer = 8, fraction = 2, message = "The amount has too many digits")
    private BigDecimal amount;

    /** Defaults to today. */
    @Pattern(regexp = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", message = "dateBs must be YYYY-MM-DD (BS)")
    @BsDate
    private String dateBs;

    @Size(max = 300, message = "The note can be at most 300 characters")
    private String note;
}
