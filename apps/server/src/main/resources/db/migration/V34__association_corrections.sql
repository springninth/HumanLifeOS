ALTER TABLE understanding_associations DROP CONSTRAINT understanding_associations_status_check;
ALTER TABLE understanding_associations ADD CONSTRAINT understanding_associations_status_check CHECK(status IN ('pending','accepted','rejected','revoked'));
ALTER TABLE understanding_associations ADD COLUMN bound_target_type varchar(16) CHECK(bound_target_type IN ('project','task'));
ALTER TABLE understanding_associations ADD COLUMN bound_target_id uuid;
ALTER TABLE understanding_associations ADD COLUMN bound_target_version bigint CHECK(bound_target_version>0);
ALTER TABLE understanding_associations ADD COLUMN bound_target_snapshot jsonb;
ALTER TABLE understanding_associations ADD COLUMN binding_origin varchar(16) NOT NULL DEFAULT 'model' CHECK(binding_origin IN ('model','manual'));
ALTER TABLE understanding_associations ADD COLUMN manual_reason varchar(800) NOT NULL DEFAULT '';
ALTER TABLE understanding_associations ADD CONSTRAINT association_bound_target_complete CHECK(
 (bound_target_type IS NULL AND bound_target_id IS NULL AND bound_target_version IS NULL AND bound_target_snapshot IS NULL)
 OR (bound_target_type IS NOT NULL AND bound_target_id IS NOT NULL AND bound_target_version IS NOT NULL AND bound_target_snapshot IS NOT NULL)
);
CREATE UNIQUE INDEX understanding_associations_active_binding ON understanding_associations(
 job_id,quote_start,quote_end,(coalesce(bound_target_type,target_type)),(coalesce(bound_target_id,target_id))
) WHERE status='accepted';
CREATE INDEX understanding_associations_bound_target ON understanding_associations(bound_target_type,bound_target_id) WHERE status='accepted';
