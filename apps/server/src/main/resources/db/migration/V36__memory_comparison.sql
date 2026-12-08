ALTER TABLE understanding_jobs ADD COLUMN memory_comparison_context jsonb;
ALTER TABLE understanding_chunks ADD COLUMN memory_comparison_context jsonb;
ALTER TABLE memory_understanding_candidates ADD COLUMN replaces_memory_id uuid REFERENCES memory_items(id);
ALTER TABLE memory_understanding_candidates ADD COLUMN replaces_memory_revision bigint CHECK(replaces_memory_revision>0);
ALTER TABLE memory_understanding_candidates ADD COLUMN replacement_applied boolean NOT NULL DEFAULT false;
ALTER TABLE memory_understanding_candidates ADD CONSTRAINT memory_replacement_target_pair CHECK((replaces_memory_id IS NULL)=(replaces_memory_revision IS NULL));
ALTER TABLE memory_understanding_candidates ADD CONSTRAINT memory_replacement_applied CHECK(NOT replacement_applied OR (status='accepted' AND replaces_memory_id IS NOT NULL AND accepted_memory_id IS NOT NULL AND replaces_memory_id<>accepted_memory_id));
CREATE INDEX memory_replacements_old ON memory_understanding_candidates(replaces_memory_id) WHERE replacement_applied;
CREATE INDEX memory_replacements_new ON memory_understanding_candidates(accepted_memory_id) WHERE replacement_applied;
