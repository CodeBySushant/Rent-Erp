-- V41 (batch 33): property photo, and owner identity re-verification.

-- ── Property photo ──────────────────────────────────────────────────────────
-- One cropped photo per property (PNG, JPG or WebP, at most 2 MB), uploaded
-- with purpose PROPERTY_IMAGE. Properties without one show the app's stock
-- pictures.
ALTER TABLE stored_files DROP CONSTRAINT chk_stored_files_purpose;
ALTER TABLE stored_files ADD CONSTRAINT chk_stored_files_purpose CHECK (purpose IN (
    'KYC_ID_FRONT', 'KYC_ID_BACK', 'KYC_SELFIE', 'METER_PHOTO', 'PAYMENT_PROOF',
    'PAYMENT_QR', 'PROFILE_PHOTO', 'AGREEMENT', 'REQUEST_PHOTO', 'OTHER', 'SUPPORT_ATTACHMENT',
    'PROPERTY_IMAGE'));

ALTER TABLE properties ADD COLUMN image_file_id UUID REFERENCES stored_files (id);

-- ── Owner identity review ───────────────────────────────────────────────────
-- Room for a developer / admin review: SUBMITTED until someone reviews it.
-- The app still gives the verified tick on SUBMITTED, as before.
ALTER TABLE owner_identity
    ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'SUBMITTED',
    ADD COLUMN reviewed_at   TIMESTAMPTZ,
    ADD COLUMN reviewed_by   UUID REFERENCES users (id),
    ADD COLUMN review_note   TEXT;
ALTER TABLE owner_identity ADD CONSTRAINT chk_owner_identity_review
    CHECK (review_status IN ('SUBMITTED', 'APPROVED', 'REJECTED'));

-- ── Re-verification requests ────────────────────────────────────────────────
-- A verified user asks to replace their documents. PENDING until an admin
-- decides; APPROVED lets them upload new documents once, which makes it
-- COMPLETED (the replaced files are kept here for the record). One open
-- (PENDING or APPROVED) request per user and side.
CREATE TABLE identity_reverification_requests (
    id                       UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                  UUID         NOT NULL REFERENCES users (id),
    side                     VARCHAR(10)  NOT NULL DEFAULT 'OWNER',
    reason                   TEXT,
    status                   VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    requested_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    decided_at               TIMESTAMPTZ,
    decided_by               UUID         REFERENCES users (id),
    decision_note            TEXT,
    completed_at             TIMESTAMPTZ,
    previous_id_type         VARCHAR(30),
    previous_id_front_file_id UUID        REFERENCES stored_files (id),
    previous_id_back_file_id  UUID        REFERENCES stored_files (id),
    previous_selfie_file_id   UUID        REFERENCES stored_files (id),
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    version                  BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_reverify_side   CHECK (side IN ('OWNER', 'TENANT')),
    CONSTRAINT chk_reverify_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'COMPLETED', 'CANCELLED'))
);
CREATE UNIQUE INDEX uq_reverify_open ON identity_reverification_requests (user_id, side)
    WHERE status IN ('PENDING', 'APPROVED');
CREATE INDEX idx_reverify_status ON identity_reverification_requests (status, requested_at DESC);
