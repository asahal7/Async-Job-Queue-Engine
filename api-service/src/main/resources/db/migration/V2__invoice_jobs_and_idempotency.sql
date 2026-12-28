-- Jobs become invoice-extraction jobs with an optional client-supplied idempotency key.
ALTER TABLE jobs RENAME COLUMN payload TO input_text;
ALTER TABLE jobs ALTER COLUMN type   TYPE VARCHAR(50);
ALTER TABLE jobs ALTER COLUMN status TYPE VARCHAR(30);

-- Store instants with a time zone so services in different zones agree.
ALTER TABLE jobs ALTER COLUMN created_at TYPE TIMESTAMPTZ USING created_at AT TIME ZONE 'UTC';
ALTER TABLE jobs ALTER COLUMN updated_at TYPE TIMESTAMPTZ USING updated_at AT TIME ZONE 'UTC';
UPDATE jobs SET updated_at = created_at WHERE updated_at IS NULL;
ALTER TABLE jobs ALTER COLUMN updated_at SET NOT NULL;

-- Idempotency-Key header: at most one job per key; the request hash detects a key reused for a different body.
ALTER TABLE jobs ADD COLUMN idempotency_key VARCHAR(255);
ALTER TABLE jobs ADD COLUMN request_hash    VARCHAR(64);
ALTER TABLE jobs ADD CONSTRAINT uq_jobs_idempotency_key UNIQUE (idempotency_key);
