CREATE TABLE knowledge_archive_jobs (
 id uuid PRIMARY KEY,
 status varchar(16) NOT NULL CHECK(status IN ('queued','running','ready','failed','interrupted')),
 options jsonb NOT NULL,
 progress jsonb NOT NULL DEFAULT '{"phase":"queued","records":0,"history":0,"assets":0,"issues":0}',
 manifest jsonb,
 bytes bigint,
 sha256 varchar(64),
 error_code varchar(64),message varchar(800),
 created_at timestamptz NOT NULL DEFAULT now(),started_at timestamptz,finished_at timestamptz
);
