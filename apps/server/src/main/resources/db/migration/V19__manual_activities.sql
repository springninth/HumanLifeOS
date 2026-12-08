CREATE TABLE manual_activities (
    id uuid PRIMARY KEY,
    activity_date date NOT NULL,
    kind varchar(16) NOT NULL CHECK (kind IN ('software', 'game')),
    name varchar(200) NOT NULL CHECK (length(btrim(name)) > 0),
    duration_seconds integer CHECK (duration_seconds BETWEEN 1 AND 86400),
    start_local time without time zone,
    end_local time without time zone,
    note text CHECK (note IS NULL OR length(note) <= 4000),
    steam_account_id varchar(100),
    steam_app_id integer CHECK (steam_app_id IS NULL OR steam_app_id > 0),
    reconciliation varchar(16) CHECK (reconciliation IN ('same_activity', 'separate')),
    manic_common_id integer,
    manic_application varchar(200),
    revision bigint NOT NULL DEFAULT 1,
    deleted_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((start_local IS NULL) = (end_local IS NULL)),
    CHECK (start_local IS NULL OR start_local < end_local),
    CHECK ((reconciliation IS NULL) = (manic_common_id IS NULL)),
    CHECK ((reconciliation IS NULL) = (manic_application IS NULL))
);

CREATE INDEX manual_activities_date_idx ON manual_activities(activity_date, created_at) WHERE deleted_at IS NULL;
