CREATE TABLE repair_requests (
    id UUID PRIMARY KEY,
    client_name VARCHAR(200) NOT NULL,
    gpu_model VARCHAR(100) NOT NULL,
    issue_description VARCHAR(500) NOT NULL,
    status VARCHAR(32) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0
);

CREATE INDEX idx_repair_requests_status ON repair_requests(status);
