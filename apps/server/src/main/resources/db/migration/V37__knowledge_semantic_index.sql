CREATE TABLE knowledge_semantic_settings (
 id uuid PRIMARY KEY DEFAULT '00000000-0000-4000-8000-000000000037', enabled boolean NOT NULL DEFAULT false,
 generation bigint NOT NULL DEFAULT 1, revision bigint NOT NULL DEFAULT 1,
 last_scan_at timestamptz, error_code text, message text, updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO knowledge_semantic_settings DEFAULT VALUES;
CREATE TABLE knowledge_semantic_documents (
 type text NOT NULL,id text NOT NULL,source_version text NOT NULL,source_hash text NOT NULL,
 state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','running','indexed','failed')),
 fingerprint text,segment_count integer NOT NULL DEFAULT 0,error_code text,message text,
 seen_scan uuid,build_token uuid,indexed_at timestamptz,updated_at timestamptz NOT NULL DEFAULT now(),PRIMARY KEY(type,id)
);
CREATE TABLE knowledge_semantic_segments (
 type text NOT NULL,id text NOT NULL,ordinal integer NOT NULL,scope text NOT NULL,
 start_offset integer,end_offset integer,snippet text NOT NULL,embedding real[] NOT NULL CHECK(array_length(embedding,1)=512),
 PRIMARY KEY(type,id,ordinal),FOREIGN KEY(type,id) REFERENCES knowledge_semantic_documents(type,id) ON DELETE CASCADE
);
CREATE INDEX knowledge_semantic_pending ON knowledge_semantic_documents(state,type,id);
