-- V43 (batch 36): Skip a month's meter reading, and the "Update skipped meter
-- reading" task for a tenant who moves in onto a skipped meter.
--
-- meter_reading_skips: the owner skipped this meter's reading for the period
-- that closes on period_close_bs (the bill date). Nothing is billed from it
-- that month; the next reading's units cover both months.
CREATE TABLE meter_reading_skips (
    id               UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    meter_id         UUID         NOT NULL REFERENCES meters (id),
    property_id      UUID         NOT NULL REFERENCES properties (id),
    period_close_bs  VARCHAR(10)  NOT NULL,
    skipped_by       UUID,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_meter_reading_skip UNIQUE (meter_id, period_close_bs)
);
CREATE INDEX idx_meter_reading_skips_property ON meter_reading_skips (property_id, period_close_bs);

-- reading_tasks: a reading someone has to take outside the monthly round.
-- MOVE_IN_SKIPPED: a tenant moved in onto a meter whose last monthly reading
-- was skipped; the reading taken now is where their units start.
--   OPEN      waiting for the tenant's photo or the owner's entry
--   LOCKED    a tenant's reading waits for the owner (never expires)
--   DONE      the reading is confirmed
--   EXPIRED   untouched when the meter's next monthly reading opened
--   REPLACED  a newer newcomer's task on the same meter took over
CREATE TABLE reading_tasks (
    id               UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    property_id      UUID         NOT NULL REFERENCES properties (id),
    meter_id         UUID         NOT NULL REFERENCES meters (id),
    membership_id    UUID         NOT NULL REFERENCES tenant_property_memberships (id),
    kind             VARCHAR(30)  NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    move_in_bs       VARCHAR(10)  NOT NULL,
    expires_on_bs    VARCHAR(10)  NOT NULL,
    reading_id       UUID,
    replaced_by      UUID REFERENCES reading_tasks (id),
    closed_at        TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_reading_task_kind   CHECK (kind IN ('MOVE_IN_SKIPPED')),
    CONSTRAINT chk_reading_task_status CHECK (status IN ('OPEN','LOCKED','DONE','EXPIRED','REPLACED'))
);
-- One live task per meter.
CREATE UNIQUE INDEX uq_reading_task_live ON reading_tasks (meter_id) WHERE status IN ('OPEN','LOCKED');
CREATE INDEX idx_reading_tasks_property ON reading_tasks (property_id, status);
CREATE INDEX idx_reading_tasks_membership ON reading_tasks (membership_id, status);
