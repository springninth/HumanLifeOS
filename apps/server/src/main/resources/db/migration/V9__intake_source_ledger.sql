CREATE TABLE intake_assets (
 sha256 char(64) PRIMARY KEY,
 bytes bigint NOT NULL CHECK (bytes >= 0),
 created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE intake_source_locations (
 id uuid PRIMARY KEY,
 asset_sha256 char(64) NOT NULL REFERENCES intake_assets(sha256),
 batch varchar(120) NOT NULL,
 relative_path text NOT NULL,
 source_created_at timestamptz,
 file_modified_at timestamptz NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(batch, relative_path)
);

CREATE TABLE intake_capture_references (
 id uuid PRIMARY KEY,
 capture_id uuid NOT NULL REFERENCES captures(id),
 source_id uuid NOT NULL REFERENCES intake_source_locations(id),
 locator text NOT NULL DEFAULT '',
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(capture_id, source_id, locator)
);
CREATE INDEX intake_references_capture ON intake_capture_references(capture_id, created_at, id);
