CREATE TABLE inbox_decisions (
 id uuid PRIMARY KEY,
 kind varchar(20) NOT NULL CHECK (kind IN ('collection','finance','memory')),
 target_id uuid NOT NULL,
 decision varchar(20) NOT NULL CHECK (decision IN ('snooze','dismiss','restore')),
 snoozed_until date,
 evidence_token varchar(64) NOT NULL,
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(kind,target_id),
 CHECK ((decision='snooze') = (snoozed_until IS NOT NULL))
);
CREATE INDEX inbox_decisions_target ON inbox_decisions(kind,target_id);
