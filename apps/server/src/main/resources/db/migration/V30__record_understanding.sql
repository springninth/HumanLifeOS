CREATE TABLE understanding_settings (
 id uuid PRIMARY KEY DEFAULT '00000000-0000-4000-8000-000000000053',
 auto_enabled boolean NOT NULL DEFAULT false,
 revision bigint NOT NULL DEFAULT 1,
 updated_at timestamptz NOT NULL DEFAULT now(),
 CHECK(id='00000000-0000-4000-8000-000000000053')
);
INSERT INTO understanding_settings(auto_enabled) VALUES(false);
CREATE TABLE understanding_jobs (
 id uuid PRIMARY KEY,
 source_type varchar(20) NOT NULL CHECK(source_type IN ('capture','journal')),
 source_id uuid NOT NULL,
 source_revision bigint NOT NULL CHECK(source_revision>0),
 source_hash varchar(64) NOT NULL,
 source_text text NOT NULL CHECK(length(source_text)<=12000),
 source_date date,
 linked_context jsonb NOT NULL DEFAULT '[]',
 provider varchar(40) NOT NULL DEFAULT 'codex_chatgpt',
 trigger_type varchar(20) NOT NULL DEFAULT 'manual' CHECK(trigger_type IN ('manual','auto')),
 model varchar(100) NOT NULL,
 schema_version integer NOT NULL DEFAULT 1,
 status varchar(20) NOT NULL CHECK(status IN ('queued','running','succeeded','failed','blocked','stale','cancelled')),
 attempt integer NOT NULL DEFAULT 0 CHECK(attempt BETWEEN 0 AND 2),
 lease_token uuid,
 lease_until timestamptz,
 error_code varchar(100),
 message varchar(500) NOT NULL,
 coverage varchar(20) NOT NULL DEFAULT 'full' CHECK(coverage='full'),
 output_json jsonb,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(source_type,source_id,source_revision)
);
CREATE INDEX understanding_jobs_queue ON understanding_jobs(status,created_at,id);
CREATE TABLE understanding_candidates (
 id uuid PRIMARY KEY,
 job_id uuid NOT NULL REFERENCES understanding_jobs(id),
 source_type varchar(20) NOT NULL CHECK(source_type IN ('capture','journal')),
 source_id uuid NOT NULL,
 source_revision bigint NOT NULL,
 source_hash varchar(64) NOT NULL,
 quote_start integer NOT NULL CHECK(quote_start>=0),
 quote_end integer NOT NULL CHECK(quote_end>quote_start),
 quote text NOT NULL,
 classification varchar(20) NOT NULL CHECK(classification IN ('occurred','planned','negated','uncertain')),
 proposal jsonb NOT NULL,
 existing_targets jsonb NOT NULL DEFAULT '[]',
 accepted_targets jsonb NOT NULL DEFAULT '[]',
 dedupe_key varchar(64) NOT NULL,
 status varchar(20) NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','accepted')),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(job_id,dedupe_key)
);
CREATE TABLE understanding_record_links (
 candidate_id uuid NOT NULL REFERENCES understanding_candidates(id),
 source_type varchar(20) NOT NULL CHECK(source_type IN ('capture','journal')),
 source_id uuid NOT NULL,
 source_revision bigint NOT NULL,
 target_type varchar(32) NOT NULL CHECK(target_type IN ('event','finance_manual_record','finance_ledger_event','collection')),
 target_id uuid NOT NULL,
 PRIMARY KEY(candidate_id,target_type,target_id)
);
CREATE INDEX understanding_links_source ON understanding_record_links(source_type,source_id,source_revision);
ALTER TABLE inbox_decisions DROP CONSTRAINT inbox_decisions_kind_check;
ALTER TABLE inbox_decisions ADD CONSTRAINT inbox_decisions_kind_check CHECK(kind IN ('collection','finance','memory','understanding'));
ALTER TABLE daily_events ADD COLUMN source_journal_id uuid REFERENCES journals(id);
ALTER TABLE daily_events ADD COLUMN source_journal_revision bigint;
ALTER TABLE daily_events ADD CONSTRAINT daily_event_single_source CHECK(source_capture_id IS NULL OR source_journal_id IS NULL);
