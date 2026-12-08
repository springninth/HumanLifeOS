CREATE TABLE finance_ledger_events (
 id uuid PRIMARY KEY, batch_id uuid NOT NULL REFERENCES finance_batches(id),
 group_id uuid NOT NULL REFERENCES finance_groups(id),
 kind varchar(24) NOT NULL CHECK(kind IN ('expense','refund','own_transfer','duplicate')),
 event_date date NOT NULL, amount numeric(18,2) NOT NULL CHECK(amount>0),
 title text NOT NULL, category text NOT NULL, origin varchar(40) NOT NULL CHECK(origin IN ('rules_wechat_merchant_v1','user_relation')),
 relation_id uuid, active boolean NOT NULL DEFAULT true, revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(batch_id,group_id)
);
CREATE INDEX finance_ledger_events_batch_day ON finance_ledger_events(batch_id,event_date,id);
CREATE TABLE finance_ledger_relations (
 id uuid PRIMARY KEY, batch_id uuid NOT NULL REFERENCES finance_batches(id),
 kind varchar(40) NOT NULL CHECK(kind IN ('refund_link','transfer_pair','cross_platform_same_amount')),
 left_group_id uuid NOT NULL REFERENCES finance_groups(id), right_group_id uuid NOT NULL REFERENCES finance_groups(id),
 keep_group_id uuid REFERENCES finance_groups(id), note text NOT NULL DEFAULT '',
 active boolean NOT NULL DEFAULT true, revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 CHECK(left_group_id<>right_group_id)
);
CREATE INDEX finance_ledger_relations_batch ON finance_ledger_relations(batch_id,active);
ALTER TABLE finance_ledger_events ADD CONSTRAINT finance_ledger_event_relation_fk
 FOREIGN KEY (relation_id) REFERENCES finance_ledger_relations(id);
