-- Failure tracking.
ALTER TABLE jobs RENAME COLUMN error_message TO last_error;
ALTER TABLE jobs ALTER COLUMN last_error TYPE TEXT;
ALTER TABLE jobs ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0;

-- Fencing token: goes up on every claim and is never reset. A worker may only write its outcome while
-- its token is still current, so a worker that was presumed dead cannot overwrite a newer attempt.
ALTER TABLE jobs ADD COLUMN claim_token BIGINT NOT NULL DEFAULT 0;

-- Used by the stale-job sweeper.
CREATE INDEX ix_jobs_active ON jobs (updated_at) WHERE status IN ('PENDING', 'PROCESSING');
