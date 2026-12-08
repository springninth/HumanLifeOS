CREATE TABLE memory_profile_runs (
    revision bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    attempt_day date NOT NULL UNIQUE,
    fingerprint text NOT NULL,
    as_of date NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('running','succeeded','failed')),
    input_references jsonb NOT NULL,
    profile jsonb,
    error_code varchar(80),
    generated_at timestamptz
);
