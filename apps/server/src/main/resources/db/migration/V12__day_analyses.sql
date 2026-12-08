CREATE TABLE day_analyses (
 id uuid PRIMARY KEY,
 analysis_date date NOT NULL UNIQUE,
 body text NOT NULL CHECK (length(body) BETWEEN 1 AND 50000 AND length(btrim(body)) > 0),
 context_text text NOT NULL CHECK (length(context_text) <= 50000),
 source_label varchar(40) NOT NULL CHECK (source_label = 'ChatGPT 手动整理'),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
