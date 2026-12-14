-- V44 (batch 37): rejecting a tenant's meter reading with a reason.
--
-- meter_reading_rejections: the owner rejected a tenant's monthly reading. The
-- pending reading itself is still removed (the reading chain only ever holds
-- PENDING and CONFIRMED rows), so the tenant can send a new one; this row keeps
-- what was sent and why it was refused, for the tenant's screen and the record.
CREATE TABLE meter_reading_rejections (
    id               UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    meter_id         UUID           NOT NULL REFERENCES meters (id),
    property_id      UUID           NOT NULL REFERENCES properties (id),
    period_close_bs  VARCHAR(10)    NOT NULL,
    reading_value    NUMERIC(12, 2) NOT NULL,
    reading_date_bs  VARCHAR(20)    NOT NULL,
    photo_url        VARCHAR(500),
    submitted_by     UUID,
    reason           VARCHAR(300)   NOT NULL,
    rejected_by      UUID,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    version          BIGINT         NOT NULL DEFAULT 0
);
CREATE INDEX idx_meter_reading_rejections_meter ON meter_reading_rejections (meter_id, period_close_bs, created_at DESC);

-- The skipped-meter reading task keeps the reason of its last rejection until
-- a new reading is sent.
ALTER TABLE reading_tasks ADD COLUMN reject_reason VARCHAR(300);
