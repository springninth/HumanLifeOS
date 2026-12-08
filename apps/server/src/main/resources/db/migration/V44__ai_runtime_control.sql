CREATE TABLE ai_runtime_settings (
 id integer PRIMARY KEY CHECK(id=1),model varchar(160),effort varchar(20),paused boolean NOT NULL DEFAULT false,revision bigint NOT NULL DEFAULT 1,
 last_runtime jsonb,updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO ai_runtime_settings(id) VALUES(1);
ALTER TABLE understanding_jobs ADD COLUMN model_effort varchar(20),ADD COLUMN model_settings_revision bigint;
ALTER TABLE understanding_chunks ADD COLUMN model varchar(160),ADD COLUMN model_effort varchar(20),ADD COLUMN model_settings_revision bigint;
ALTER TABLE knowledge_answer_turns ADD COLUMN model_effort varchar(20),ADD COLUMN model_settings_revision bigint,ADD COLUMN stage_runtimes jsonb NOT NULL DEFAULT '{}';
