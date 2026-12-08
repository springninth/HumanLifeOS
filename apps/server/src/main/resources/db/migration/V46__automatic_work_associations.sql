ALTER TABLE understanding_associations
  ADD COLUMN acceptance_origin varchar(16) CHECK (acceptance_origin IN ('automatic','human')),
  ADD COLUMN automation jsonb;

UPDATE understanding_associations
SET acceptance_origin='human'
WHERE status IN ('accepted','revoked');

ALTER TABLE understanding_associations
  ADD CONSTRAINT understanding_associations_acceptance_origin_state CHECK (
    status NOT IN ('accepted','revoked') OR acceptance_origin IS NOT NULL
  );
