ALTER TABLE understanding_jobs DROP CONSTRAINT understanding_jobs_source_text_check;
ALTER TABLE understanding_jobs ADD CONSTRAINT understanding_jobs_source_text_check CHECK(length(source_text)<=200000);
ALTER TABLE understanding_jobs DROP CONSTRAINT understanding_jobs_status_check;
ALTER TABLE understanding_jobs ADD CONSTRAINT understanding_jobs_status_check CHECK(status IN ('queued','running','succeeded','failed','blocked','stale','cancelled','paused'));
ALTER TABLE understanding_jobs DROP CONSTRAINT understanding_jobs_coverage_check;
ALTER TABLE understanding_jobs ADD CONSTRAINT understanding_jobs_coverage_check CHECK(coverage IN ('none','partial','full'));
ALTER TABLE understanding_jobs ADD COLUMN calls_granted integer NOT NULL DEFAULT 0 CHECK(calls_granted>=0);
ALTER TABLE understanding_jobs ADD COLUMN calls_remaining integer NOT NULL DEFAULT 0 CHECK(calls_remaining>=0);
ALTER TABLE understanding_jobs ADD COLUMN calls_used integer NOT NULL DEFAULT 0 CHECK(calls_used>=0);
CREATE TABLE understanding_chunks (
 id uuid PRIMARY KEY,job_id uuid NOT NULL REFERENCES understanding_jobs(id),chunk_index integer NOT NULL,
 core_start integer NOT NULL,core_end integer NOT NULL,input_start integer NOT NULL,input_end integer NOT NULL,
 input_hash varchar(64) NOT NULL,boundary_warning varchar(100),
 status varchar(20) NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','running','succeeded','failed','stale')),
 attempt integer NOT NULL DEFAULT 0,lease_token uuid,lease_until timestamptz,
 output_json jsonb,error_code varchar(100),message varchar(500) NOT NULL DEFAULT '尚未处理',
 created_at timestamptz NOT NULL DEFAULT now(),updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(job_id,chunk_index),CHECK(core_start>=0 AND core_end>core_start AND input_start<=core_start AND input_end>=core_end AND input_end-input_start<=12000)
);
CREATE INDEX understanding_chunks_queue ON understanding_chunks(job_id,status,chunk_index);
ALTER TABLE understanding_candidates ADD COLUMN chunk_id uuid REFERENCES understanding_chunks(id);
ALTER TABLE understanding_candidates ADD COLUMN reference_review_required boolean NOT NULL DEFAULT false;
ALTER TABLE memory_understanding_candidates ADD COLUMN chunk_id uuid REFERENCES understanding_chunks(id);
