package com.renterp.domain.charge.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.UUID;

/** The property charges this tenant does NOT pay. Empty = every charge applies. */
@Getter
@Setter
public class SetTenantChargesRequest {

    @NotNull(message = "excludedChargeIds is required (send [] for none)")
    @Size(max = 100)
    private List<@NotNull UUID> excludedChargeIds;
}
