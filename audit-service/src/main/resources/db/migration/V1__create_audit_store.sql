CREATE TABLE audit_entries (
    id UUID PRIMARY KEY,
    event_type VARCHAR(120) NOT NULL,
    subject VARCHAR(240) NOT NULL,
    request_id VARCHAR(64),
    traceparent VARCHAR(80),
    event_occurred_at TIMESTAMPTZ NOT NULL,
    received_at TIMESTAMPTZ NOT NULL,
    payload TEXT NOT NULL
);
CREATE INDEX idx_audit_received_at ON audit_entries(received_at DESC);

-- Inbox: eventId защищает локальный эффект от повторной доставки.
CREATE TABLE processed_messages (
    event_id UUID PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL
);
