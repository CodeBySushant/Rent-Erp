package com.renterp.domain.identity.dto;

import jakarta.validation.constraints.Size;

/** Batch 33: why the user wants to replace their documents (optional). */
public record ReverificationRequestBody(@Size(max = 500) String reason) {
}
