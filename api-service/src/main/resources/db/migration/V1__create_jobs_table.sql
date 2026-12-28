-- Baseline: the schema Hibernate previously generated with ddl-auto=update.
CREATE TABLE jobs (
    id            UUID         PRIMARY KEY,
    type          VARCHAR(255) NOT NULL,
    payload       TEXT         NOT NULL,
    status        VARCHAR(255) NOT NULL
                  CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'FAILED')),
    error_message VARCHAR(255),
    created_at    TIMESTAMP(6) NOT NULL,
    updated_at    TIMESTAMP(6)
);
