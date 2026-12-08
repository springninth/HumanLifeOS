CREATE TABLE finance_accounts (
 id uuid PRIMARY KEY,
 platform varchar(20) NOT NULL CHECK(platform IN ('wechat','alipay')),
 name varchar(120) NOT NULL,
 owner varchar(20) NOT NULL CHECK(owner IN ('self','other','unknown')),
 notes varchar(1000) NOT NULL DEFAULT '',
 active boolean NOT NULL,
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX finance_accounts_platform_name ON finance_accounts(platform,lower(name));
CREATE TABLE finance_source_accounts (
 id uuid PRIMARY KEY,
 batch_id uuid NOT NULL REFERENCES finance_batches(id),
 source_key varchar(64) NOT NULL,
 account_id uuid REFERENCES finance_accounts(id),
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(batch_id,source_key)
);
