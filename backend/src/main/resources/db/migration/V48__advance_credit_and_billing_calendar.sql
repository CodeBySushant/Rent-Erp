-- Batch 41: advance credit (CR-44, CR-15), unpaid-bill reminders (CR-32, no
-- schema) and the billing calendar choice (CR-57).

-- CR-57: each property bills by BS or AD months, chosen when it is created.
-- Billing still runs on BS months; AD is recorded for later.
ALTER TABLE properties ADD COLUMN billing_calendar VARCHAR(2) NOT NULL DEFAULT 'BS';
ALTER TABLE properties ADD CONSTRAINT chk_properties_billing_calendar
    CHECK (billing_calendar IN ('BS', 'AD'));

-- CR-44: money paid ahead, outside a bill. A tenant records it (the owner
-- approves or rejects) or the owner records it (approved at once). Approved
-- credit goes on the next bill generated: first the deposit shortfall (CR-15),
-- then the bill; what is left carries forward, and at move-out is refunded
-- with the deposit.
CREATE TABLE advance_credits (
    id                  UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    membership_id       UUID          NOT NULL REFERENCES tenant_property_memberships (id),
    property_id         UUID          NOT NULL REFERENCES properties (id),
    amount              NUMERIC(10,2) NOT NULL,
    paid_on_bs          VARCHAR(10)   NOT NULL,
    method              VARCHAR(20)   NOT NULL,
    reference           VARCHAR(100),
    note                VARCHAR(300),
    proof_file_id       UUID          REFERENCES stored_files (id),
    recorded_by_tenant  BOOLEAN       NOT NULL,
    status              VARCHAR(10)   NOT NULL,
    submitted_by        UUID          REFERENCES users (id),
    decided_by          UUID          REFERENCES users (id),
    decided_at          TIMESTAMPTZ,
    reject_reason       VARCHAR(300),
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    version             BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_advance_credit_amount CHECK (amount > 0),
    CONSTRAINT chk_advance_credit_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    CONSTRAINT chk_advance_credit_method CHECK (method IN ('CASH', 'BANK', 'WALLET', 'OTHER'))
);
CREATE INDEX idx_advance_credits_membership ON advance_credits (membership_id, status);
CREATE INDEX idx_advance_credits_property ON advance_credits (property_id, status);

-- What each bill took from the credit: paid the bill, filled the deposit
-- shortfall, or (settlement) left over and refunded with the deposit.
ALTER TABLE tenant_bills ADD COLUMN credit_applied_amount NUMERIC(10,2) NOT NULL DEFAULT 0;
ALTER TABLE tenant_bills ADD COLUMN credit_to_deposit_amount NUMERIC(10,2) NOT NULL DEFAULT 0;
ALTER TABLE tenant_bills ADD COLUMN credit_to_refund_amount NUMERIC(10,2) NOT NULL DEFAULT 0;
