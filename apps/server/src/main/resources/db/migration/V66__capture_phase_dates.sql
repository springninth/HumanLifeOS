ALTER TABLE captures
  ADD COLUMN phase_dates jsonb NOT NULL DEFAULT '[]'::jsonb;

ALTER TABLE captures
  ADD CONSTRAINT captures_phase_dates_array CHECK (jsonb_typeof(phase_dates) = 'array'),
  ADD CONSTRAINT captures_phase_dates_limit CHECK (jsonb_array_length(phase_dates) <= 31);

CREATE INDEX captures_phase_dates_gin ON captures USING gin (phase_dates)
  WHERE deleted_at IS NULL;
