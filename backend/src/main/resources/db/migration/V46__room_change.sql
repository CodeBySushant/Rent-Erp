-- Batch 39: room change (flow map "Room change": CR-36, CR-45, CR-46, CR-54, CR-63, MR-008).
--
-- The owner ticks rooms to remove and Available rooms to add, picks the date
-- and keeps or edits the rent. The change is final on its date; each meter
-- whose link changes for the tenant gets a move-day reading task.

CREATE TABLE room_changes (
    id                UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    membership_id     UUID          NOT NULL REFERENCES tenant_property_memberships (id),
    property_id       UUID          NOT NULL REFERENCES properties (id),
    effective_bs      VARCHAR(10)   NOT NULL,
    removed_room_ids  VARCHAR(2000) NOT NULL DEFAULT '',
    added_room_ids    VARCHAR(2000) NOT NULL DEFAULT '',
    kept_room_ids     VARCHAR(2000) NOT NULL DEFAULT '',
    old_rent          NUMERIC(10,2) NOT NULL,
    new_rent          NUMERIC(10,2) NOT NULL,
    rent_adjustment   NUMERIC(10,2),
    created_by        UUID          REFERENCES users (id),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    version           BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_room_changes_membership ON room_changes (membership_id);
CREATE INDEX idx_room_changes_property ON room_changes (property_id, effective_bs);

-- The meters whose link changes for the tenant (a meter shared by old and new
-- rooms is not read, CR-36 / CR-45): LEAVE = only on old rooms, JOIN = only on new.
CREATE TABLE room_change_meters (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    room_change_id  UUID         NOT NULL REFERENCES room_changes (id),
    meter_id        UUID         NOT NULL REFERENCES meters (id),
    direction       VARCHAR(10)  NOT NULL,
    task_id         UUID         REFERENCES reading_tasks (id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_room_change_meter_direction CHECK (direction IN ('LEAVE', 'JOIN')),
    CONSTRAINT uq_room_change_meter UNIQUE (room_change_id, meter_id)
);

-- Move-day reading task of a room change (CR-54).
ALTER TABLE reading_tasks DROP CONSTRAINT chk_reading_task_kind;
ALTER TABLE reading_tasks ADD CONSTRAINT chk_reading_task_kind
    CHECK (kind IN ('MOVE_IN_SKIPPED', 'MOVE_OUT_CLOSING', 'ROOM_CHANGE'));

-- MR-008: one live move-day task per meter and date, whether it closes a
-- move-out or serves a room change.
DROP INDEX uq_reading_task_live_closing;
CREATE UNIQUE INDEX uq_reading_task_live_move_day ON reading_tasks (meter_id, move_in_bs)
    WHERE kind IN ('MOVE_OUT_CLOSING', 'ROOM_CHANGE') AND status IN ('OPEN', 'LOCKED');
