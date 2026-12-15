package com.renterp.domain.tenancy.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Batch 39 (V46): a room change (CR-45, CR-46, CR-63). The owner removes some
 * of the tenant's rooms and adds Available ones from a date; the rent is kept
 * or edited. Final on its date: billing never waits for the move-day readings.
 * Room ids are stored comma-separated.
 */
@Entity
@Table(name = "room_changes")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class RoomChange extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "membership_id", nullable = false, columnDefinition = "uuid")
    private UUID membershipId;

    @Column(name = "property_id", nullable = false, columnDefinition = "uuid")
    private UUID propertyId;

    /** The first day in the new rooms. */
    @Column(name = "effective_bs", nullable = false, length = 10)
    private String effectiveBs;

    @Column(name = "removed_room_ids", nullable = false, length = 2000)
    @Builder.Default
    private String removedRoomIds = "";

    @Column(name = "added_room_ids", nullable = false, length = 2000)
    @Builder.Default
    private String addedRoomIds = "";

    @Column(name = "kept_room_ids", nullable = false, length = 2000)
    @Builder.Default
    private String keptRoomIds = "";

    @Column(name = "old_rent", nullable = false, precision = 10, scale = 2)
    private BigDecimal oldRent;

    @Column(name = "new_rent", nullable = false, precision = 10, scale = 2)
    private BigDecimal newRent;

    /** Rent difference for days already billed, put on the next bill (CR-46); null when none. */
    @Column(name = "rent_adjustment", precision = 10, scale = 2)
    private BigDecimal rentAdjustment;

    @Column(name = "created_by", columnDefinition = "uuid")
    private UUID createdBy;
}
