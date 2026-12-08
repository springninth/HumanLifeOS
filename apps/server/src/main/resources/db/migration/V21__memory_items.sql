CREATE TABLE memory_items (
 id uuid PRIMARY KEY,
 claim text NOT NULL CHECK (length(btrim(claim)) BETWEEN 1 AND 2000),
 kind varchar(30) NOT NULL CHECK (kind IN ('fact','experience','preference')),
 status varchar(20) NOT NULL DEFAULT 'active' CHECK (status IN ('active','retired')),
 source_type varchar(20) NOT NULL CHECK (source_type IN ('daily_event','capture','journal')),
 source_id uuid NOT NULL,
 source_revision bigint NOT NULL CHECK (source_revision > 0),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX memory_items_status ON memory_items(status,created_at DESC,id);
CREATE INDEX memory_items_source ON memory_items(source_type,source_id);
