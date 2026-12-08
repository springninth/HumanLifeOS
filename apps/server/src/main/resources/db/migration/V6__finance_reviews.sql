CREATE TABLE finance_reviews (
 id uuid PRIMARY KEY REFERENCES finance_groups(id),
 status varchar(20) NOT NULL CHECK(status IN ('pending','deferred','reviewed')),
 notes varchar(2000) NOT NULL DEFAULT '',
 rule_version integer NOT NULL,
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
