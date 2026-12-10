ALTER TABLE repair_requests
    ADD COLUMN priority VARCHAR(16) NOT NULL DEFAULT 'NORMAL';

ALTER TABLE repair_requests
    ADD CONSTRAINT chk_repair_requests_priority
        CHECK (priority IN ('LOW', 'NORMAL', 'HIGH'));
