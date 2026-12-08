CREATE TABLE finance_batches (
 id uuid PRIMARY KEY, source_batch varchar(100) NOT NULL UNIQUE,
 content_hash varchar(64) NOT NULL, file_count integer NOT NULL,
 group_count integer NOT NULL, observation_count integer NOT NULL,
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE finance_groups (
 id uuid PRIMARY KEY, batch_id uuid NOT NULL REFERENCES finance_batches(id),
 platform varchar(20) NOT NULL, transaction_id text NOT NULL, direction varchar(30) NOT NULL,
 observation_count integer NOT NULL, variant_count integer NOT NULL, last_time varchar(30) NOT NULL,
 search_text text NOT NULL, payload text NOT NULL,
 UNIQUE(batch_id,platform,transaction_id,direction)
);
CREATE INDEX finance_groups_page ON finance_groups(batch_id,last_time DESC,id);
CREATE TABLE finance_parties (
 id uuid PRIMARY KEY, platform varchar(20) NOT NULL CHECK(platform IN ('wechat','alipay')),
 alias varchar(200) NOT NULL, relationship varchar(20) NOT NULL CHECK(relationship IN ('self','father','mother','employer','other','unknown')),
 notes varchar(1000) NOT NULL DEFAULT '', active boolean NOT NULL DEFAULT true,
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(platform,alias)
);
