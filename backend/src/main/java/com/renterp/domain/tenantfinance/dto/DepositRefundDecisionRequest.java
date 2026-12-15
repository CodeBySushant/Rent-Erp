package com.renterp.domain.tenantfinance.dto;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** Batch 38 (CR-28): the tenant rejects a refund (optional reason for the owner). */
@Getter
@Setter
public class DepositRefundDecisionRequest {

    @Size(max = 300, message = "Keep the reason under 300 characters.")
    private String reason;
}
