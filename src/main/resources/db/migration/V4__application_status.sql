-- Stage 6: where each offer stands, so you never apply twice.
ALTER TABLE offer
    ADD COLUMN application_status VARCHAR(16) NOT NULL DEFAULT 'NEW'
        CHECK (application_status IN ('NEW', 'APPLIED', 'INTERVIEW', 'OFFER', 'REJECTED', 'WITHDRAWN')),
    ADD COLUMN applied_at        TIMESTAMP WITH TIME ZONE,
    ADD COLUMN application_ref   VARCHAR(255),   -- the company's reference, e.g. Thales R0344270
    ADD COLUMN application_note  TEXT;

CREATE INDEX idx_offer_application_status ON offer (application_status);
