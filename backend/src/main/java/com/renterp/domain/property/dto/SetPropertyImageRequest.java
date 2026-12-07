package com.renterp.domain.property.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** Batch 33: the uploaded (PROPERTY_IMAGE) file that becomes the property's photo. */
public record SetPropertyImageRequest(@NotNull UUID fileId) {
}
