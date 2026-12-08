ALTER TABLE journals ADD COLUMN deleted_at timestamptz;
ALTER TABLE journals DROP CONSTRAINT journals_journal_date_key;
CREATE UNIQUE INDEX journals_active_journal_date ON journals(journal_date) WHERE deleted_at IS NULL;
CREATE OR REPLACE VIEW understanding_sources AS
 SELECT 'capture'::text AS source_type,id AS source_id,revision AS source_revision,content AS body,occurred_on AS source_date,deleted_at IS NULL AS available FROM captures
 UNION ALL SELECT 'journal',id,revision,body,journal_date,deleted_at IS NULL FROM journals
 UNION ALL SELECT 'source',id,revision,body,document_date,present FROM source_documents;
