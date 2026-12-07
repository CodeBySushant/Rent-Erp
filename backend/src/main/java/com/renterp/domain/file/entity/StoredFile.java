package com.renterp.domain.file.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/** Metadata for one uploaded file (V15). Append-only apart from the soft delete. */
@Entity
@Table(name = "stored_files")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StoredFile {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "owner_user_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID ownerUserId;

    // Set at upload, or once afterwards when an upload without a property is
    // attached to a bill / meter / request of that property (H5) - so the
    // property's owner and managers can open it.
    @Column(name = "property_id", columnDefinition = "uuid")
    private UUID propertyId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, updatable = false)
    private FilePurpose purpose;

    @Column(name = "content_type", nullable = false, length = 100, updatable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;

    @Column(nullable = false, length = 64, updatable = false)
    private String sha256;

    @Column(name = "storage_key", nullable = false, length = 255, unique = true, updatable = false)
    private String storageKey;

    @Column(name = "original_name", length = 255, updatable = false)
    private String originalName;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    public enum FilePurpose {
        KYC_ID_FRONT, KYC_ID_BACK, KYC_SELFIE, METER_PHOTO, PAYMENT_PROOF,
        PAYMENT_QR, PROFILE_PHOTO, AGREEMENT, REQUEST_PHOTO, OTHER,
        /** Contact Support attachment (V29): photo or PDF, readable by its owner and admins only. */
        SUPPORT_ATTACHMENT,
        /** Batch 33 (V41): a property's cropped photo; at most 2 MB. */
        PROPERTY_IMAGE;

        /** Batch 33: a lower size cap than the general one, or 0 for none. */
        public long maxBytes() {
            return this == PROPERTY_IMAGE ? 2L * 1024 * 1024 : 0;
        }

        /** Photos only: no PDF where the app shows the file as an image. */
        public boolean imagesOnly() {
            return switch (this) {
                case KYC_SELFIE, METER_PHOTO, PAYMENT_QR, PROFILE_PHOTO, REQUEST_PHOTO, PROPERTY_IMAGE -> true;
                default -> false;
            };
        }
    }
}
