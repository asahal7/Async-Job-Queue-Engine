-- Transactional outbox: "a message must be sent for this job", written in the same transaction as the job.
CREATE TABLE outbox (
    id               BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    job_id           UUID        NOT NULL REFERENCES jobs (id),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at     TIMESTAMPTZ,
    publish_attempts INTEGER     NOT NULL DEFAULT 0,
    last_error       TEXT
);

-- The publisher only ever looks for unpublished rows, so keep that index small.
CREATE INDEX ix_outbox_unpublished ON outbox (id) WHERE published_at IS NULL;
