-- Confirmations made before this migration have no observation fingerprint and require reconfirmation.
ALTER TABLE manual_activities ADD COLUMN manic_observation_fingerprint char(64);

ALTER TABLE manual_activities ADD CONSTRAINT manual_activity_fingerprint_requires_reconciliation
    CHECK (manic_observation_fingerprint IS NULL OR reconciliation IS NOT NULL);
