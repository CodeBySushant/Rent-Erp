package com.renterp.domain.tenancy.dto;

import com.renterp.common.validation.BsDate;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Batch 39: a room change (CR-45, CR-46). The owner ticks the tenant's rooms
 * to remove and Available rooms to add, picks the first day in the new rooms,
 * and keeps or edits the total monthly rent.
 */
@Getter
@Setter
public class RoomChangeRequest {

    private List<UUID> removeRoomIds = new ArrayList<>();

    private List<UUID> addRoomIds = new ArrayList<>();

    @NotBlank(message = "effectiveDateBs is required")
    @Pattern(regexp = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", message = "effectiveDateBs must be YYYY-MM-DD (BS)")
    @BsDate
    private String effectiveDateBs;

    /** The new total monthly rent for all rooms; null keeps the current total (CR-46). */
    @PositiveOrZero @Digits(integer = 8, fraction = 2)
    private BigDecimal monthlyRent;
}
