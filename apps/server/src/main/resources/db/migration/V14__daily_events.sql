CREATE TABLE daily_events (
 id uuid PRIMARY KEY,
 event_date date NOT NULL,
 category varchar(80) NOT NULL CHECK (length(btrim(category)) BETWEEN 1 AND 80),
 title varchar(200) NOT NULL CHECK (length(btrim(title)) BETWEEN 1 AND 200),
 body text NOT NULL DEFAULT '' CHECK (length(body) <= 20000),
 status varchar(20) NOT NULL DEFAULT 'unknown' CHECK (status IN ('occurred','planned','changed','cancelled','unknown')),
 project_id uuid REFERENCES projects(id),
 source_capture_id uuid REFERENCES captures(id),
 collection_id uuid REFERENCES collections(id),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 deleted_at timestamptz
);
CREATE INDEX daily_events_day ON daily_events(event_date,created_at,id) WHERE deleted_at IS NULL;
CREATE INDEX daily_events_project ON daily_events(project_id,event_date) WHERE deleted_at IS NULL AND project_id IS NOT NULL;
