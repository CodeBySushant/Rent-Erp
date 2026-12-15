package com.renterp.domain.tenancy.entity;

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
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

/**
 * Batch 39 (V46): a meter whose link changes for the tenant in a room change
 * (CR-36 / CR-45) and its move-day reading task (CR-54). A meter shared by the
 * old and new rooms is not listed: it is not read.
 */
@Entity
@Table(name = "room_change_meters")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class RoomChangeMeter extends BaseAuditEntity {

    /** LEAVE: the tenant is only on it in the old rooms. JOIN: only in the new rooms. */
    public enum Direction { LEAVE, JOIN }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "room_change_id", nullable = false, columnDefinition = "uuid")
    private UUID roomChangeId;

    @Column(name = "meter_id", nullable = false, columnDefinition = "uuid")
    private UUID meterId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Direction direction;

    /** The move-day task (possibly shared with a move-out on the same meter and date, MR-008). */
    @Column(name = "task_id", columnDefinition = "uuid")
    private UUID taskId;
}
