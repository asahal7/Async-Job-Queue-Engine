-- Outcome of an extraction. result only ever holds values that passed validation in Java.
ALTER TABLE jobs ADD COLUMN result         JSONB;
ALTER TABLE jobs ADD COLUMN review_reasons JSONB;
ALTER TABLE jobs ADD COLUMN raw_output     TEXT;   -- what the model said, kept for whoever reviews the job

ALTER TABLE jobs DROP CONSTRAINT jobs_status_check;
ALTER TABLE jobs ADD CONSTRAINT jobs_status_check
    CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'NEEDS_REVIEW', 'FAILED'));
