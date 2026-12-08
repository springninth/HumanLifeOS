CREATE TABLE memory_understanding_candidates (
 id uuid PRIMARY KEY, job_id uuid NOT NULL REFERENCES understanding_jobs(id),
 source_type varchar(20) NOT NULL CHECK(source_type IN ('capture','journal')), source_id uuid NOT NULL,
 source_revision bigint NOT NULL CHECK(source_revision>0), source_hash varchar(64) NOT NULL,
 quote text NOT NULL, quote_start integer NOT NULL CHECK(quote_start>=0), quote_end integer NOT NULL CHECK(quote_end>quote_start),
 claim text NOT NULL CHECK(length(btrim(claim)) BETWEEN 1 AND 2000),
 kind varchar(30) NOT NULL CHECK(kind IN ('fact','experience','preference')),
 basis varchar(20) NOT NULL DEFAULT 'explicit' CHECK(basis='explicit'), reason varchar(500) NOT NULL,
 status varchar(20) NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','accepted','rejected')),
 accepted_memory_id uuid REFERENCES memory_items(id), accepted_memory_revision bigint,
 created_memory boolean NOT NULL DEFAULT false, revision bigint NOT NULL DEFAULT 1,
 dedupe_key varchar(64) NOT NULL, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(job_id,dedupe_key)
);
CREATE INDEX memory_candidates_source ON memory_understanding_candidates(source_type,source_id,source_revision);
ALTER TABLE memory_items ADD COLUMN origin varchar(30) NOT NULL DEFAULT 'manual' CHECK(origin IN ('manual','understanding_confirmed'));
ALTER TABLE memory_items ADD COLUMN basis varchar(20) NOT NULL DEFAULT 'explicit' CHECK(basis='explicit');
ALTER TABLE memory_items ADD COLUMN evidence_quote text;
ALTER TABLE memory_items ADD COLUMN source_hash varchar(64);
ALTER TABLE memory_items ADD COLUMN understanding_candidate_id uuid REFERENCES memory_understanding_candidates(id);
