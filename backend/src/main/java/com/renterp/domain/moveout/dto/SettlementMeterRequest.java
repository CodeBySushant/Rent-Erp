package com.renterp.domain.moveout.dto;

import com.renterp.domain.moveout.entity.MoveOutMeter;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

/**
 * Batch 38: how the owner closes one of the leaver's meters. Proceed without
 * reading needs {@code acknowledgeUncharged} after the MR-010 warning.
 */
@Getter
@Setter
public class SettlementMeterRequest {

    @NotNull(message = "Choose how to close this meter.")
    private MoveOutMeter.Mode mode;

    private boolean acknowledgeUncharged;
}
