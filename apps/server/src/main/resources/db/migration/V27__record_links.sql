-- This slice intentionally supports only a daily event and a manual money fact.
-- Endpoint order is canonical, so reversed requests cannot create duplicates.
CREATE TABLE record_links (
 id uuid PRIMARY KEY,
 relation_type varchar(32) NOT NULL DEFAULT 'same_experience' CHECK(relation_type='same_experience'),
 left_type varchar(32) NOT NULL CHECK(left_type='event'),
 left_id uuid NOT NULL REFERENCES daily_events(id),
 right_type varchar(32) NOT NULL CHECK(right_type='finance_manual_record'),
 right_id uuid NOT NULL REFERENCES finance_manual_records(id),
 revision bigint NOT NULL DEFAULT 1,
 deleted_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX record_links_active_pair ON record_links(left_id,right_id) WHERE deleted_at IS NULL;
CREATE INDEX record_links_active_right ON record_links(right_id,id) WHERE deleted_at IS NULL;
