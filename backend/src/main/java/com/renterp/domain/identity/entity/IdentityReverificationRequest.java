package com.renterp.domain.identity.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.Instant;
import java.util.UUID;

/**
 * Batch 33 (V41): a verified user asks to replace their identity documents.
 * PENDING until a developer / admin decides; APPROVED lets the user upload
 * new documents once, which makes it COMPLETED and keeps the replaced files
 * here. REJECTED (with a note) ends it; they may ask again. The database
 * allows one open (PENDING or APPROVED) request per user and side.
 */
@Entity
@Table(name = "identity_reverification_requests")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class IdentityReverificationRequest extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, columnDefinition = "uuid", updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    @Builder.Default
    private Side side = Side.OWNER;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Status status = Status.PENDING;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by", columnDefinition = "uuid")
    private UUID decidedBy;

    @Column(name = "decision_note", columnDefinition = "TEXT")
    private String decisionNote;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "previous_id_type", length = 30)
    private String previousIdType;

    @Column(name = "previous_id_front_file_id", columnDefinition = "uuid")
    private UUID previousIdFrontFileId;

    @Column(name = "previous_id_back_file_id", columnDefinition = "uuid")
    private UUID previousIdBackFileId;

    @Column(name = "previous_selfie_file_id", columnDefinition = "uuid")
    private UUID previousSelfieFileId;

    public enum Side { OWNER, TENANT }

    public enum Status { PENDING, APPROVED, REJECTED, COMPLETED, CANCELLED }

    public boolean isOpen() {
        return status == Status.PENDING || status == Status.APPROVED;
    }
}
