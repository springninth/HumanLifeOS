CREATE TABLE range_analyses (
 id uuid PRIMARY KEY,
 from_date date NOT NULL,
 to_date date NOT NULL,
 finance_batch uuid REFERENCES finance_batches(id),
 body text NOT NULL CHECK (length(body) BETWEEN 1 AND 50000 AND length(btrim(body)) > 0),
 context_text text NOT NULL CHECK (length(context_text) BETWEEN 1 AND 15000),
 context_hash char(64) NOT NULL,
 source_label varchar(40) NOT NULL CHECK (source_label IN ('ChatGPT 手动整理', 'Codex · ChatGPT')),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 CHECK (from_date <= to_date),
 CHECK (to_date - from_date <= 30)
);

CREATE UNIQUE INDEX range_analyses_period_batch ON range_analyses (
 from_date,to_date,coalesce(finance_batch,'00000000-0000-0000-0000-000000000000'::uuid)
);
