ALTER TABLE understanding_jobs ADD COLUMN association_supported boolean NOT NULL DEFAULT false;
ALTER TABLE understanding_jobs ADD COLUMN association_context jsonb;
ALTER TABLE understanding_chunks ADD COLUMN association_context jsonb;
CREATE TABLE understanding_associations (
 id uuid PRIMARY KEY,
 job_id uuid NOT NULL REFERENCES understanding_jobs(id),
 chunk_id uuid REFERENCES understanding_chunks(id),
 quote_start integer NOT NULL CHECK(quote_start>=0),
 quote_end integer NOT NULL CHECK(quote_end>quote_start),
 quote text NOT NULL,
 reason varchar(800) NOT NULL,
 target_type varchar(16) NOT NULL CHECK(target_type IN ('project','task')),
 target_id uuid NOT NULL,
 target_version bigint NOT NULL,
 target_snapshot jsonb NOT NULL,
 status varchar(16) NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','accepted','rejected')),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(job_id,quote_start,quote_end,target_type,target_id)
);
CREATE INDEX understanding_associations_target ON understanding_associations(target_type,target_id) WHERE status='accepted';
