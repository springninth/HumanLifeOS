CREATE TABLE analytics_views (
 id uuid PRIMARY KEY,
 name varchar(80) NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 80),
 from_date date NOT NULL,
 to_date date NOT NULL,
 finance_batch_id uuid,
 selected_day date,
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 deleted_at timestamptz,
 CHECK (to_date >= from_date AND to_date - from_date BETWEEN 0 AND 729),
 CHECK (selected_day IS NULL OR selected_day BETWEEN from_date AND to_date)
);

CREATE INDEX analytics_views_updated ON analytics_views(updated_at DESC,id DESC);
