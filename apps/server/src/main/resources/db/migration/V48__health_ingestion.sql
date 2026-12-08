CREATE TABLE health_connections (
  id uuid PRIMARY KEY,
  region varchar(8) NOT NULL CHECK (region IN ('cn','ru','de','sg','us')),
  account_hash varchar(64),
  state varchar(24) NOT NULL CHECK (state IN ('disconnected','authorized','reauth_required')),
  auto_sync_enabled boolean NOT NULL DEFAULT true,
  authorized_at timestamptz,
  last_sync_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX health_one_connection ON health_connections ((true));

CREATE TABLE health_qr_sessions (
  id uuid PRIMARY KEY,
  connection_id uuid NOT NULL REFERENCES health_connections(id),
  region varchar(8) NOT NULL,
  state varchar(20) NOT NULL DEFAULT 'waiting',
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE health_sync_runs (
  id uuid PRIMARY KEY,
  connection_id uuid NOT NULL REFERENCES health_connections(id),
  state varchar(20) NOT NULL CHECK (state IN ('queued','running','succeeded','partial','failed')),
  start_date date NOT NULL,
  end_date date NOT NULL,
  started_at timestamptz,
  finished_at timestamptz,
  error_code varchar(80),
  added integer NOT NULL DEFAULT 0,
  updated integer NOT NULL DEFAULT 0,
  unchanged integer NOT NULL DEFAULT 0,
  metric_result jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX health_sync_runs_recent ON health_sync_runs(created_at DESC);

CREATE TABLE health_observations (
  id uuid PRIMARY KEY,
  connection_id uuid NOT NULL REFERENCES health_connections(id),
  metric varchar(24) NOT NULL CHECK (metric IN ('sleep','heart_rate','daily_activity')),
  source_key text NOT NULL,
  identity_basis varchar(40) NOT NULL,
  source_schema_version varchar(80) NOT NULL,
  source_payload jsonb NOT NULL,
  normalized jsonb NOT NULL,
  source_hash varchar(64) NOT NULL,
  source_time bigint,
  zone_offset integer,
  zone_name text,
  observed_at timestamptz,
  ended_at timestamptz,
  observed_date date NOT NULL,
  collected_at timestamptz NOT NULL,
  synced_at timestamptz NOT NULL DEFAULT now(),
  revision bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(connection_id,metric,source_key)
);
CREATE INDEX health_observations_by_day ON health_observations(connection_id,observed_date,metric);
