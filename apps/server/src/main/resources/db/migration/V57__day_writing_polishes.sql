CREATE TABLE day_writing_polishes (
 id uuid PRIMARY KEY, sequence_id bigserial UNIQUE NOT NULL, writing_date date NOT NULL, source_hash text NOT NULL,
 source_snapshot jsonb NOT NULL, source_body text NOT NULL,
 status text NOT NULL CHECK(status IN ('queued','running','succeeded','failed')),
 body text, error_code text, message text, model text, model_effort text,
 model_settings_revision bigint, lease_until timestamptz, next_attempt_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX day_writing_polishes_date ON day_writing_polishes(writing_date,sequence_id DESC);
CREATE UNIQUE INDEX day_writing_polishes_one_active ON day_writing_polishes(writing_date) WHERE status IN ('queued','running');
