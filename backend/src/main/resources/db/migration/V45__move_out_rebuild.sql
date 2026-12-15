-- V45 (batch 38): move-out rebuild - Force Vacate, Paths A/B/C, settlement
-- bill, tenant-approved deposit refunds (flow map CR-08, CR-13, CR-15, CR-17,
-- CR-22/27, CR-47, CR-48, CR-49, CR-54, CR-60, MR-008, MR-010).
--
-- A billing cycle is the BS month (the existing billing model): a cycle end is
-- the last day of a BS month.

-- ── move_outs ─────────────────────────────────────────────────────────────
-- VACATED: the tenancy ended on the vacate date; the settlement bill is not
-- issued yet. REJECTED: the owner refused the tenant's request. REPLACED: a
-- newer Force Vacate took its place before its settlement was generated.
ALTER TABLE move_outs DROP CONSTRAINT chk_move_outs_status;
ALTER TABLE move_outs ADD CONSTRAINT chk_move_outs_status
    CHECK (status IN ('NOTICE_GIVEN', 'APPROVED', 'VACATED', 'SETTLED', 'REJECTED', 'CANCELLED', 'REPLACED'));

DROP INDEX uq_move_outs_open_per_membership;
CREATE UNIQUE INDEX uq_move_outs_open_per_membership ON move_outs (membership_id)
    WHERE status IN ('NOTICE_GIVEN', 'APPROVED', 'VACATED');

ALTER TABLE move_outs
    ADD COLUMN kind                  VARCHAR(20)   NOT NULL DEFAULT 'REQUEST',
    ADD COLUMN path                  VARCHAR(1),
    ADD COLUMN notice_days           INTEGER,
    ADD COLUMN notice_shortfall_days INTEGER,
    ADD COLUMN reject_reason         VARCHAR(300),
    ADD COLUMN rejected_by           UUID          REFERENCES users (id),
    ADD COLUMN rejected_at           TIMESTAMPTZ,
    ADD COLUMN vacated_at            TIMESTAMPTZ,
    ADD COLUMN cancel_requested_at   TIMESTAMPTZ,
    ADD COLUMN replaced_by           UUID          REFERENCES move_outs (id),
    ADD COLUMN settlement_bill_id    UUID,
    ADD COLUMN rent_charged          NUMERIC(10,2),
    ADD COLUMN rent_credited         NUMERIC(10,2),
    ADD COLUMN advance_credited      NUMERIC(10,2),
    -- Rent credit larger than everything the settlement bill charges: owed
    -- back to the tenant, refunded with the deposit.
    ADD COLUMN refundable_credit     NUMERIC(10,2),
    ADD CONSTRAINT chk_move_outs_kind CHECK (kind IN ('REQUEST', 'FORCE_VACATE')),
    ADD CONSTRAINT chk_move_outs_path CHECK (path IS NULL OR path IN ('A', 'B', 'C'));

-- Ad hoc charges the owner adds on the settlement event (CR-48).
CREATE TABLE move_out_charges (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    move_out_id  UUID          NOT NULL REFERENCES move_outs (id),
    description  VARCHAR(200)  NOT NULL,
    amount       NUMERIC(10,2) NOT NULL,
    created_by   UUID          REFERENCES users (id),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    version      BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_move_out_charge_amount CHECK (amount > 0)
);
CREATE INDEX idx_move_out_charges_move_out ON move_out_charges (move_out_id);

-- How the owner closes each of the leaver's meters (CR-49, MR-010):
--   READING          the closing reading cuts the meter; units = the leaver's
--                    equal share of every stretch up to it.
--   ESTIMATE         one estimate of the leaver's units; final; the others on
--                    the meter are capped at the stretch units minus it.
--   PROCEED_WITHOUT  no reading; the leaver's day share is billed to nobody.
-- from_bs .. to_bs is the leaver's unbilled stretch (from the last reading
-- their bills covered to the cut / vacate date).
CREATE TABLE move_out_meters (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    move_out_id  UUID          NOT NULL REFERENCES move_outs (id),
    meter_id     UUID          NOT NULL REFERENCES meters (id),
    mode         VARCHAR(20)   NOT NULL,
    from_bs      VARCHAR(10)   NOT NULL,
    to_bs        VARCHAR(10)   NOT NULL,
    reading_id   UUID,
    units        NUMERIC(12,2),
    days         INTEGER,
    basis        VARCHAR(300),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    version      BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_move_out_meter_mode CHECK (mode IN ('READING', 'ESTIMATE', 'PROCEED_WITHOUT'))
);
CREATE UNIQUE INDEX uq_move_out_meter ON move_out_meters (move_out_id, meter_id);
CREATE INDEX idx_move_out_meters_meter ON move_out_meters (meter_id, to_bs);

-- ── Closing reading tasks (CR-54, MR-008) ───────────────────────────────────
-- A Path A/B closing reading is a reading task like the skipped-meter one.
-- move_in_bs holds the task's event date: the vacate date for a closing task.
-- Two settlements on one meter and date share one task.
ALTER TABLE reading_tasks DROP CONSTRAINT chk_reading_task_kind;
ALTER TABLE reading_tasks ADD CONSTRAINT chk_reading_task_kind
    CHECK (kind IN ('MOVE_IN_SKIPPED', 'MOVE_OUT_CLOSING'));
DROP INDEX uq_reading_task_live;
CREATE UNIQUE INDEX uq_reading_task_live ON reading_tasks (meter_id)
    WHERE kind = 'MOVE_IN_SKIPPED' AND status IN ('OPEN', 'LOCKED');
CREATE UNIQUE INDEX uq_reading_task_live_closing ON reading_tasks (meter_id, move_in_bs)
    WHERE kind = 'MOVE_OUT_CLOSING' AND status IN ('OPEN', 'LOCKED');

-- How many days before the vacate date the closing reading task opens (CR-54).
ALTER TABLE properties ADD COLUMN move_day_task_days SMALLINT NOT NULL DEFAULT 2;
ALTER TABLE properties ADD CONSTRAINT chk_properties_move_day_task_days
    CHECK (move_day_task_days BETWEEN 0 AND 15);

-- ── Settlement bill (CR-13, CR-48) ─────────────────────────────────────────
-- A settlement bill belongs to a move-out, not to a monthly billing run. It is
-- made as a draft, reviewed, then confirmed once; it is never edited.
ALTER TABLE tenant_bills ALTER COLUMN billing_run_id DROP NOT NULL;
ALTER TABLE tenant_bills
    ADD COLUMN is_settlement BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN move_out_id   UUID    REFERENCES move_outs (id),
    ADD CONSTRAINT chk_tenant_bills_run_or_settlement
        CHECK (billing_run_id IS NOT NULL OR (is_settlement AND move_out_id IS NOT NULL));
CREATE UNIQUE INDEX uq_tenant_bills_settlement_live ON tenant_bills (move_out_id)
    WHERE is_settlement AND status <> 'CANCELLED';

ALTER TABLE move_outs ADD CONSTRAINT fk_move_outs_settlement_bill
    FOREIGN KEY (settlement_bill_id) REFERENCES tenant_bills (id);

-- ── Deposit refund (CR-15, CR-24, CR-28) ───────────────────────────────────
-- The deposit never pays bills. After the settlement bill is issued the owner
-- starts a refund (never more than is left), the tenant approves or rejects
-- it. One pending at a time; an approved refund never changes.
-- advance_part / deposit_part: how an approved refund was split between the
-- unused advance left after the settlement bill and the deposit.
CREATE TABLE deposit_refunds (
    id                UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    membership_id     UUID          NOT NULL REFERENCES tenant_property_memberships (id),
    property_id       UUID          NOT NULL REFERENCES properties (id),
    move_out_id       UUID          NOT NULL REFERENCES move_outs (id),
    amount            NUMERIC(10,2) NOT NULL,
    advance_part      NUMERIC(10,2) NOT NULL DEFAULT 0,
    deposit_part      NUMERIC(10,2) NOT NULL DEFAULT 0,
    method            VARCHAR(20)   NOT NULL,
    proof_file_id     UUID,
    note              VARCHAR(300),
    status            VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    requested_by      UUID          NOT NULL REFERENCES users (id),
    requested_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    decided_at        TIMESTAMPTZ,
    reject_reason     VARCHAR(300),
    reminders_sent    INTEGER       NOT NULL DEFAULT 0,
    last_reminder_at  TIMESTAMPTZ,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    version           BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_deposit_refund_amount CHECK (amount > 0),
    CONSTRAINT chk_deposit_refund_method CHECK (method IN ('CASH', 'BANK', 'WALLET', 'OTHER')),
    CONSTRAINT chk_deposit_refund_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'))
);
CREATE UNIQUE INDEX uq_deposit_refund_pending ON deposit_refunds (membership_id) WHERE status = 'PENDING';
CREATE INDEX idx_deposit_refunds_membership ON deposit_refunds (membership_id, created_at);

-- The deposit history gets a REFUNDED entry for each approved refund.
ALTER TABLE tenant_deposit_entries DROP CONSTRAINT chk_deposit_entry_kind;
ALTER TABLE tenant_deposit_entries ADD CONSTRAINT chk_deposit_entry_kind
    CHECK (kind IN ('RECEIVED', 'CORRECTION', 'AGREED', 'REFUNDED'));
