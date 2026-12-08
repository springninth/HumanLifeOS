CREATE TABLE source_documents (
 id uuid PRIMARY KEY, vault_key varchar(64) NOT NULL, relative_path text NOT NULL,
 title text NOT NULL, body text NOT NULL, content_hash varchar(64) NOT NULL,
 document_date date, present boolean NOT NULL DEFAULT true,
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(), source_modified_at timestamptz NOT NULL,
 UNIQUE(vault_key,relative_path)
);
CREATE INDEX source_documents_date ON source_documents(document_date);
CREATE TABLE collections (
 id uuid PRIMARY KEY, title varchar(200) NOT NULL,
 kind varchar(20) NOT NULL CHECK(kind IN ('device','box','game','photo','ticket','trip','other')),
 notes text NOT NULL DEFAULT '', occurred_on date, amount numeric(14,2) CHECK(amount>=0),
 project_id uuid REFERENCES projects(id), source_document_id uuid REFERENCES source_documents(id),
 parent_id uuid REFERENCES collections(id), deleted_at timestamptz,
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 CHECK(parent_id IS DISTINCT FROM id)
);
CREATE INDEX collections_date ON collections(occurred_on);
