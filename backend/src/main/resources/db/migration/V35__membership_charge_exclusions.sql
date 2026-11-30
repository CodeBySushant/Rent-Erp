-- ============================================================
-- V35: per-tenant applicable charges (owner, 30 Nov).
--
-- Every active charge of a property (Charge Settings) applies to every
-- tenant unless the owner unticks it for that tenant on Add Tenant or the
-- tenant's page. Only the exclusions are stored, so existing tenants keep
-- paying every charge and a charge added later applies to everyone.
--
-- Billing: a FIXED_PER_TENANT charge is skipped for an excluded tenant; a
-- SHARED charge is split only between the tenants it applies to.
-- ============================================================

CREATE TABLE membership_charge_exclusions (
    membership_id       UUID          NOT NULL REFERENCES tenant_property_memberships (id),
    charge_template_id  UUID          NOT NULL REFERENCES charge_templates (id),
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    PRIMARY KEY (membership_id, charge_template_id)
);

CREATE INDEX idx_charge_exclusions_charge ON membership_charge_exclusions (charge_template_id);
