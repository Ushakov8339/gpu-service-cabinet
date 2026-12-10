-- Ключ идемпотентности живёт в той же базе, что и заявка: эффект и снимок ответа фиксируются вместе.
CREATE TABLE idempotency_keys (
    principal_id VARCHAR(200) NOT NULL,
    operation VARCHAR(80) NOT NULL,
    operation_key UUID NOT NULL,
    request_fingerprint CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('IN_PROGRESS', 'COMPLETED')),
    repair_id UUID,
    response_json TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL DEFAULT (clock_timestamp() + INTERVAL '24 hours'),
    PRIMARY KEY (principal_id, operation, operation_key),
    CHECK ((state = 'IN_PROGRESS' AND repair_id IS NULL AND response_json IS NULL)
        OR (state = 'COMPLETED' AND repair_id IS NOT NULL AND response_json IS NOT NULL))
);

-- Истёкший ключ не переиспользуется для нового эффекта; индекс нужен фоновой очистке.
CREATE INDEX idx_idempotency_expiry ON idempotency_keys(expires_at);
