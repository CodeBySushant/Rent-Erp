package com.renterp.domain.identity.dto;

import jakarta.validation.constraints.Size;

/** Batch 33 (admin): a note with the decision; required when rejecting. */
public record ReverificationDecisionBody(@Size(max = 500) String note) {
}
