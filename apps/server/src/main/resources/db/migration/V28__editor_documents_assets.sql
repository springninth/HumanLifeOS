ALTER TABLE captures ADD COLUMN content_doc jsonb;
ALTER TABLE journals ADD COLUMN content_doc jsonb;
ALTER TABLE captures DROP CONSTRAINT captures_content_check;
ALTER TABLE captures ADD CONSTRAINT captures_content_check CHECK(length(content) BETWEEN 1 AND 200000);
ALTER TABLE journals DROP CONSTRAINT journals_body_check;
ALTER TABLE journals ADD CONSTRAINT journals_body_check CHECK(length(body)<=200000);
CREATE TABLE editor_assets (
 id uuid PRIMARY KEY, name varchar(255) NOT NULL, mime_type varchar(100) NOT NULL,
 size integer NOT NULL CHECK(size BETWEEN 1 AND 20971520), kind varchar(20) NOT NULL CHECK(kind IN ('image','file')),
 sha256 varchar(64) NOT NULL UNIQUE, content bytea NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE editor_asset_links (
 type varchar(20) NOT NULL CHECK(type IN ('capture','journal')), record_id uuid NOT NULL,
 asset_id uuid NOT NULL REFERENCES editor_assets(id), PRIMARY KEY(type,record_id,asset_id)
);
