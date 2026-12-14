package com.renterp.domain.meterreading.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Batch 37: why the owner rejects a tenant's meter reading (shown to the tenant). */
@Getter
@Setter
@NoArgsConstructor
public class RejectReadingRequest {

    @NotBlank(message = "Say why the reading is rejected.")
    @Size(max = 300, message = "Keep the reason under 300 characters.")
    private String reason;
}
