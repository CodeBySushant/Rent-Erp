-- Batch 30: the meter readings each billing run billed, dated in (from, to].
-- The next run starts where the last one stopped, so every reading is billed
-- once. Older runs have none; the next run then starts at its period's
-- default (the billing day of the period's own month).
ALTER TABLE billing_runs ADD COLUMN electricity_from_bs VARCHAR(20);
ALTER TABLE billing_runs ADD COLUMN electricity_to_bs   VARCHAR(20);
