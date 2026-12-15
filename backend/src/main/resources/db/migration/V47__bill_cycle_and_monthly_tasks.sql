-- Batch 40: the bill cycle start (CR-53) and monthly readings as tasks (the
-- reading task life in the flow map: OPEN, LOCKED, DONE, SKIPPED).

-- Days before the bill date the cycle opens. NULL = the default: 3 for
-- sub-meters, 1 otherwise.
ALTER TABLE properties ADD COLUMN cycle_open_days SMALLINT;
ALTER TABLE properties ADD CONSTRAINT chk_properties_cycle_open_days
    CHECK (cycle_open_days IS NULL OR cycle_open_days BETWEEN 1 AND 15);

-- A monthly task belongs to the meter, not to one tenant (an empty meter has
-- one too, CR-35).
ALTER TABLE reading_tasks ALTER COLUMN membership_id DROP NOT NULL;

ALTER TABLE reading_tasks DROP CONSTRAINT chk_reading_task_kind;
ALTER TABLE reading_tasks ADD CONSTRAINT chk_reading_task_kind
    CHECK (kind IN ('MOVE_IN_SKIPPED', 'MOVE_OUT_CLOSING', 'ROOM_CHANGE', 'MONTHLY'));

ALTER TABLE reading_tasks DROP CONSTRAINT chk_reading_task_status;
ALTER TABLE reading_tasks ADD CONSTRAINT chk_reading_task_status
    CHECK (status IN ('OPEN', 'LOCKED', 'DONE', 'EXPIRED', 'REPLACED', 'SKIPPED'));

-- One monthly task per meter and bill date (move_in_bs holds the bill date).
CREATE UNIQUE INDEX uq_reading_task_monthly ON reading_tasks (meter_id, move_in_bs)
    WHERE kind = 'MONTHLY';
