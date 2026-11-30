-- ============================================================
-- V34: advance rent is kept as security for the last month's rent.
--
-- * Regular monthly bills no longer use the advance.
-- * A move-out gains an APPROVED step. A tenant's notice waits for the
--   owner's approval; a notice the owner gives counts as approved.
-- * The bill for the month of an approved move-out is the tenant's final
--   bill: the unused advance pays that month's rent, once. The final bill is
--   flagged so the advance can never be applied twice.
-- * At settlement the unused advance left over is refunded and recorded.
--
-- Existing data: bills already issued keep the advance they used. Owner-given
-- open notices become APPROVED; tenant-given ones stay NOTICE_GIVEN.
-- ============================================================

ALTER TABLE move_outs DROP CONSTRAINT chk_move_outs_status;
ALTER TABLE move_outs ADD CONSTRAINT chk_move_outs_status
    CHECK (status IN ('NOTICE_GIVEN', 'APPROVED', 'SETTLED', 'CANCELLED'));

DROP INDEX uq_move_outs_open_per_membership;
CREATE UNIQUE INDEX uq_move_outs_open_per_membership ON move_outs (membership_id)
    WHERE status IN ('NOTICE_GIVEN', 'APPROVED');

ALTER TABLE move_outs
    ADD COLUMN approved_by      UUID REFERENCES users (id),
    ADD COLUMN approved_at      TIMESTAMPTZ,
    ADD COLUMN advance_held     NUMERIC(10,2),
    ADD COLUMN advance_applied  NUMERIC(10,2),
    ADD COLUMN advance_refund   NUMERIC(10,2);

UPDATE move_outs
   SET status = 'APPROVED', approved_by = requested_by, approved_at = created_at
 WHERE status = 'NOTICE_GIVEN' AND requested_by_tenant = FALSE;

ALTER TABLE tenant_bills ADD COLUMN is_final_bill BOOLEAN NOT NULL DEFAULT FALSE;
