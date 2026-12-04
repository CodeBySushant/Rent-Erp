-- One account can be an owner and a tenant. Each notification says which side
-- of the app it belongs to, so each side shows only its own.
--   OWNER  : sent to the people who manage the property
--   TENANT : sent to the tenant of a tenancy
--   NULL   : about the account itself (e.g. a support reply), shown on both
ALTER TABLE notifications ADD COLUMN audience VARCHAR(10);
ALTER TABLE notifications ADD CONSTRAINT chk_notifications_audience
    CHECK (audience IS NULL OR audience IN ('OWNER', 'TENANT'));

-- Existing rows: a property notification went to its staff (owner/manager)
-- when the user has access to that property, otherwise to its tenant.
UPDATE notifications n
SET audience = CASE
        WHEN EXISTS (SELECT 1 FROM property_access pa
                     WHERE pa.property_id = n.property_id AND pa.user_id = n.user_id)
            THEN 'OWNER'
        ELSE 'TENANT'
    END
WHERE n.property_id IS NOT NULL;

CREATE INDEX idx_notifications_user_audience_created
    ON notifications (user_id, audience, created_at DESC);
