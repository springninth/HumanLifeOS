ALTER TABLE understanding_jobs ADD COLUMN purpose varchar(20) NOT NULL DEFAULT 'record' CHECK(purpose IN ('record','memory_history'));
ALTER TABLE understanding_jobs DROP CONSTRAINT understanding_jobs_source_type_source_id_source_revision_key;
ALTER TABLE understanding_jobs ADD CONSTRAINT understanding_jobs_source_purpose_key UNIQUE(source_type,source_id,source_revision,purpose);
ALTER TABLE understanding_jobs DROP CONSTRAINT understanding_jobs_source_type_check;
ALTER TABLE understanding_jobs ADD CONSTRAINT understanding_jobs_source_type_check CHECK(source_type IN ('capture','journal','source'));
ALTER TABLE memory_understanding_candidates DROP CONSTRAINT memory_understanding_candidates_source_type_check;
ALTER TABLE memory_understanding_candidates ADD CONSTRAINT memory_understanding_candidates_source_type_check CHECK(source_type IN ('capture','journal','source'));
ALTER TABLE memory_items DROP CONSTRAINT memory_items_source_type_check;
ALTER TABLE memory_items ADD CONSTRAINT memory_items_source_type_check CHECK(source_type IN ('daily_event','capture','journal','source'));
ALTER TABLE understanding_settings ADD COLUMN history_memory jsonb NOT NULL DEFAULT '{"enabled":false,"types":["capture","journal","source"],"from":null,"to":null,"include_undated":true}';
ALTER TABLE understanding_settings ADD COLUMN history_scope_revision bigint NOT NULL DEFAULT 1,ADD COLUMN history_scan_cursor varchar(100),ADD COLUMN history_scan_complete boolean NOT NULL DEFAULT false,ADD COLUMN history_scan_at timestamptz;
CREATE VIEW understanding_sources AS
 SELECT 'capture'::text AS source_type,id AS source_id,revision AS source_revision,content AS body,occurred_on AS source_date,deleted_at IS NULL AS available FROM captures
 UNION ALL SELECT 'journal',id,revision,body,journal_date,true FROM journals
 UNION ALL SELECT 'source',id,revision,body,document_date,present FROM source_documents;
CREATE TABLE memory_history_members (
 id uuid PRIMARY KEY,scope_revision bigint NOT NULL,source_type varchar(20) NOT NULL,source_id uuid NOT NULL,source_revision bigint NOT NULL,source_hash varchar(64) NOT NULL,
 source_snapshot jsonb NOT NULL,job_id uuid REFERENCES understanding_jobs(id),disposition varchar(24) NOT NULL,reason varchar(100),created_at timestamptz NOT NULL DEFAULT now(),updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(scope_revision,source_type,source_id,source_revision)
);
CREATE INDEX memory_history_scope_members ON memory_history_members(scope_revision,created_at,id);
