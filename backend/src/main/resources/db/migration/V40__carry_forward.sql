-- V40 (batch 32): carry forward unpaid balances.
--
-- When a month's bill is sent, whatever is still unpaid on the tenant's older
-- bills moves onto it as "Previous balance (<month>)". The older bill keeps its
-- charges and payments; it is marked CARRIED_FORWARD with a zero balance and a
-- link to the bill that took the money over. One row in bill_carry_forwards
-- per move is the audit trail; a cancelled run reverses its rows.

ALTER TABLE tenant_bills
    ADD COLUMN carried_in_amount  NUMERIC(10,2) NOT NULL DEFAULT 0,   -- unpaid money moved onto this bill
    ADD COLUMN carried_to_bill_id UUID REFERENCES tenant_bills (id),  -- the bill this one was moved to
    ADD COLUMN carried_out_amount NUMERIC(10,2);                      -- how much was moved

ALTER TABLE tenant_bills DROP CONSTRAINT chk_bill_payment_status;
ALTER TABLE tenant_bills ADD CONSTRAINT chk_bill_payment_status
    CHECK (payment_status IN ('UNPAID','PARTIAL','PAID','CARRIED_FORWARD'));

ALTER TABLE tenant_bills ADD CONSTRAINT chk_bill_carried_out
    CHECK ((carried_to_bill_id IS NULL AND carried_out_amount IS NULL)
        OR (carried_to_bill_id IS NOT NULL AND carried_out_amount > 0 AND payment_status = 'CARRIED_FORWARD'));

CREATE INDEX idx_tenant_bills_carried_to ON tenant_bills (carried_to_bill_id) WHERE carried_to_bill_id IS NOT NULL;

CREATE TABLE bill_carry_forwards (
    id               UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    property_id      UUID          NOT NULL REFERENCES properties (id),
    membership_id    UUID          NOT NULL REFERENCES tenant_property_memberships (id),
    from_bill_id     UUID          NOT NULL REFERENCES tenant_bills (id),
    to_bill_id       UUID          NOT NULL REFERENCES tenant_bills (id),
    from_month_bs    VARCHAR(7)    NOT NULL,
    amount           NUMERIC(10,2) NOT NULL,
    status           VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    reversed_at      TIMESTAMPTZ,
    reversal_reason  TEXT,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    version          BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_carry_amount CHECK (amount > 0),
    CONSTRAINT chk_carry_status CHECK (status IN ('ACTIVE','REVERSED')),
    CONSTRAINT chk_carry_bills  CHECK (from_bill_id <> to_bill_id)
);
-- A bill's balance is carried at most once at a time.
CREATE UNIQUE INDEX uq_carry_from_active ON bill_carry_forwards (from_bill_id) WHERE status = 'ACTIVE';
CREATE INDEX idx_carry_to ON bill_carry_forwards (to_bill_id);
CREATE INDEX idx_carry_membership ON bill_carry_forwards (membership_id);

-- A receipt sent for a bill that was later carried forward is applied to the
-- bill that holds the money now; payments.bill_id still names the bill it was sent for.
ALTER TABLE payments ADD COLUMN applied_bill_id UUID REFERENCES tenant_bills (id);
CREATE INDEX idx_payments_applied_bill ON payments (applied_bill_id) WHERE applied_bill_id IS NOT NULL;
