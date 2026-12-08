ALTER TABLE understanding_jobs DROP CONSTRAINT understanding_jobs_attempt_check;
ALTER TABLE understanding_jobs ADD CONSTRAINT understanding_jobs_attempt_check CHECK(attempt>=0);
-- Inherit exactly one already-authorized execution for old queued short jobs; never requeue failures.
UPDATE understanding_jobs SET calls_granted=1,calls_remaining=1,calls_used=0
 WHERE schema_version<3 AND status='queued' AND calls_granted=0;
