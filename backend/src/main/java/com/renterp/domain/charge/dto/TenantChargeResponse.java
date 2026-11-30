package com.renterp.domain.charge.dto;

import java.math.BigDecimal;
import java.util.UUID;

/** One of the property's active charges, and whether it applies to this tenant. */
public record TenantChargeResponse(UUID chargeTemplateId, String name, BigDecimal amount,
                                   String splitBasis, boolean applies) {
}
