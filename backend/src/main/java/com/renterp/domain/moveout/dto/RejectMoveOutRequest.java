package com.renterp.domain.moveout.dto;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** Batch 38: the owner rejects a tenant's move-out request (optional reason). */
@Getter
@Setter
public class RejectMoveOutRequest {

    @Size(max = 300, message = "Keep the reason under 300 characters.")
    private String reason;
}
