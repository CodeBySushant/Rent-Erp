package com.renterp.domain.meterreading.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Batch 36 (V43): a reading someone has to take outside the monthly round.
 *
 * <p>{@link Kind#MOVE_IN_SKIPPED} ("Update skipped meter reading", CR-51): a
 * tenant moved in onto a meter whose last monthly reading the owner skipped.
 * The reading taken now is where the newcomer's units start. It shows on the
 * owner's and the tenant's Home. The tenant sends a photo (the owner approves)
 * or the owner enters it (no approval). Untouched when the meter's next
 * monthly reading opens, it expires (MTR-079); a newer newcomer's task on the
 * same meter replaces an untouched one (CR-62). A submitted reading never
 * expires on its own.
 */
@Entity
@Table(name = "reading_tasks")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class ReadingTask extends BaseAuditEntity {

    /** MOVE_IN_SKIPPED (batch 36), MOVE_OUT_CLOSING (batch 38: a Path A/B closing reading; moveInBs holds the vacate date) or ROOM_CHANGE (batch 39: a move-day reading; moveInBs holds the move day). */
    public enum Kind { MOVE_IN_SKIPPED, MOVE_OUT_CLOSING, ROOM_CHANGE, MONTHLY }

    /** Batch 39 (MR-008): kinds whose task is a move-day reading (moveInBs holds the move day). */
    public static final Set<Kind> MOVE_DAY = EnumSet.of(Kind.MOVE_OUT_CLOSING, Kind.ROOM_CHANGE);

    /** SKIPPED (batch 40): a monthly task the owner skipped; its units roll into the next reading. */
    public enum Status { OPEN, LOCKED, DONE, EXPIRED, REPLACED, SKIPPED }

    /** Still waiting for someone (shown on Home). */
    public static final Set<Status> LIVE = EnumSet.of(Status.OPEN, Status.LOCKED);

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    @Column(name = "meter_id", nullable = false, columnDefinition = "uuid")
    private UUID meterId;

    /** The tenant the task is for; null for a MONTHLY task (it belongs to the meter, CR-35). */
    @Column(name = "membership_id", columnDefinition = "uuid")
    private UUID membershipId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Status status = Status.OPEN;

    @Column(name = "move_in_bs", nullable = false, length = 10)
    private String moveInBs;

    /** The day the meter's next monthly reading opens; an OPEN task expires then. */
    @Column(name = "expires_on_bs", nullable = false, length = 10)
    private String expiresOnBs;

    @Column(name = "reading_id", columnDefinition = "uuid")
    private UUID readingId;

    @Column(name = "replaced_by", columnDefinition = "uuid")
    private UUID replacedBy;

    @Column(name = "closed_at")
    private Instant closedAt;

    /** Batch 37: why the owner rejected the last reading; cleared when a new one is sent. */
    @Column(name = "reject_reason", length = 300)
    private String rejectReason;
}
