ALTER TABLE daily_events
 ADD COLUMN source_capture_revision bigint,
 ADD COLUMN source_excerpt text CHECK (source_excerpt IS NULL OR length(source_excerpt) <= 4000);
