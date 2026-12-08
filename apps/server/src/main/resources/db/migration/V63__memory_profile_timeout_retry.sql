ALTER TABLE memory_profile_runs
  ADD COLUMN attempt_count smallint NOT NULL DEFAULT 1 CHECK (attempt_count BETWEEN 1 AND 2);
