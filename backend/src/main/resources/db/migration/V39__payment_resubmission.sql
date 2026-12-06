-- Batch 31: a tenant's receipt sent again after the owner rejected one.
-- replaces_payment_id links the new receipt to the rejected one it replaces,
-- so the owner sees one current receipt and the rejected one as history.
-- (One waiting receipt per bill is already enforced by
-- uq_payments_pending_per_bill, V18.)
ALTER TABLE payments ADD COLUMN replaces_payment_id UUID REFERENCES payments (id);
CREATE UNIQUE INDEX uq_payments_replaces ON payments (replaces_payment_id)
    WHERE replaces_payment_id IS NOT NULL;
