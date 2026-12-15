-- Batch 42: Vacancy and Penalty settings saved to the server.
-- The property's usual move-out charge (cleaning and the like), offered on the
-- settlement as a charge the owner adds or leaves out. NULL = none.
ALTER TABLE properties ADD COLUMN move_out_charge_amount NUMERIC(10,2);
ALTER TABLE properties ADD CONSTRAINT chk_properties_move_out_charge
    CHECK (move_out_charge_amount IS NULL OR move_out_charge_amount > 0);

-- A penalty cap of 0 used to mean "no fee at all"; it now means no cap.
UPDATE properties SET penalty_cap_amount = NULL WHERE penalty_cap_amount <= 0;
