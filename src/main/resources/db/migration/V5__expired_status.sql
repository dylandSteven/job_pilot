-- 20/12/2026: EXPIRED = the offer was taken down before you applied (the site says "n'est plus disponible").
-- It leaves the apply queue like WITHDRAWN, but it does NOT count as an application.
ALTER TABLE offer DROP CONSTRAINT IF EXISTS offer_application_status_check;
ALTER TABLE offer ADD CONSTRAINT offer_application_status_check
    CHECK (application_status IN ('NEW', 'APPLIED', 'INTERVIEW', 'OFFER', 'REJECTED', 'WITHDRAWN', 'EXPIRED'));
