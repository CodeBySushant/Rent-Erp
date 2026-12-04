-- Deposit history (4 Dec): every amount received, every correction and every
-- change to the agreed deposit, so the owner and the tenant can see how the
-- deposit got to where it is. tenant_deposits.amount stays the running total
-- of what was collected.
CREATE TABLE tenant_deposit_entries (
    id             UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    membership_id  UUID           NOT NULL REFERENCES tenant_property_memberships (id),
    kind           VARCHAR(20)    NOT NULL,
    amount         NUMERIC(10,2)  NOT NULL,
    date_bs        VARCHAR(20)    NOT NULL,
    note           VARCHAR(300),
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    -- RECEIVED: money in (> 0). CORRECTION: change to the collected total (+/-).
    -- AGREED: the new agreed deposit.
    CONSTRAINT chk_deposit_entry_kind CHECK (kind IN ('RECEIVED', 'CORRECTION', 'AGREED')),
    CONSTRAINT chk_deposit_entry_received_positive CHECK (kind <> 'RECEIVED' OR amount > 0)
);

CREATE INDEX idx_deposit_entries_membership ON tenant_deposit_entries (membership_id, created_at);

-- What was already collected becomes the first entry.
INSERT INTO tenant_deposit_entries (membership_id, kind, amount, date_bs, note, created_at)
SELECT d.membership_id, 'RECEIVED', d.amount, d.received_at_bs, d.notes, d.created_at
FROM tenant_deposits d
WHERE d.amount > 0;
