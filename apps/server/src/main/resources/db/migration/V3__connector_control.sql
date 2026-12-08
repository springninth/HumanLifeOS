CREATE TABLE connector_state (
 id uuid PRIMARY KEY, name varchar(50) NOT NULL UNIQUE, paused boolean NOT NULL DEFAULT false,
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 last_attempt timestamptz, last_success timestamptz, last_error text,
 scanned integer, changed integer, missing integer, duration_ms bigint
);
INSERT INTO connector_state(id,name) VALUES('40e6c440-d602-4f76-8762-aac4497482e7','vault');
