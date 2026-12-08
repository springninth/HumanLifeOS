ALTER TABLE understanding_jobs ADD COLUMN fact_reference_supported boolean NOT NULL DEFAULT false;
ALTER TABLE understanding_associations ALTER COLUMN target_type TYPE varchar(32);
ALTER TABLE understanding_associations ALTER COLUMN bound_target_type TYPE varchar(32);
ALTER TABLE understanding_associations DROP CONSTRAINT understanding_associations_target_type_check;
ALTER TABLE understanding_associations ADD CONSTRAINT understanding_associations_target_type_check CHECK(target_type IN ('project','task','finance_manual_record','finance_ledger_event','collection'));
ALTER TABLE understanding_associations DROP CONSTRAINT understanding_associations_bound_target_type_check;
ALTER TABLE understanding_associations ADD CONSTRAINT understanding_associations_bound_target_type_check CHECK(bound_target_type IN ('project','task','finance_manual_record','finance_ledger_event','collection'));
ALTER TABLE understanding_associations ADD COLUMN fact_slot varchar(16) CHECK(fact_slot IN ('finance','collection'));
CREATE INDEX understanding_associations_fact_span ON understanding_associations(job_id,quote_start,quote_end,fact_slot) WHERE status='accepted' AND fact_slot IS NOT NULL;
