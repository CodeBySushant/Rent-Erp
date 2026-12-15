package com.renterp.domain.moveout.dto;

import com.renterp.common.validation.BsDate;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * Batch 38 (CR-47): the owner starts a move-out. A reason plus a specific date
 * (a past date is allowed) or the current / next cycle end. When the tenant is
 * already in a move-out, the owner is warned first and confirms with
 * {@code replaceExisting} (it replaces one whose settlement is not generated).
 */
@Getter
@Setter
public class ForceVacateRequest {

    @NotBlank(message = "Choose the vacate date.")
    @Pattern(regexp = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", message = "The vacate date must be YYYY-MM-DD (BS).")
    @BsDate
    private String vacateBs;

    @NotBlank(message = "Write the reason.")
    @Size(max = 500, message = "Keep the reason under 500 characters.")
    private String reason;

    private boolean replaceExisting;
}
