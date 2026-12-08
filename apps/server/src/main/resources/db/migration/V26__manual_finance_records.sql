CREATE TABLE finance_manual_records (
 id uuid PRIMARY KEY,
 event_date date NOT NULL,
 title varchar(200) NOT NULL CHECK(length(btrim(title))>0),
 kind varchar(16) NOT NULL CHECK(kind IN ('expense','income','transfer','refund')),
 amount numeric(14,2) NOT NULL CHECK(amount>0),
 category varchar(80) NOT NULL DEFAULT '其他' CHECK(length(btrim(category))>0),
 note varchar(4000) NOT NULL DEFAULT '',
 account_id uuid REFERENCES finance_accounts(id),
 collection_id uuid REFERENCES collections(id),
 revision bigint NOT NULL DEFAULT 1,
 deleted_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX finance_manual_records_day ON finance_manual_records(event_date,id) WHERE deleted_at IS NULL;
CREATE INDEX finance_manual_records_trash ON finance_manual_records(event_date,id) WHERE deleted_at IS NOT NULL;
