ALTER TABLE repair_requests
    ADD COLUMN created_at TIMESTAMP WITH TIME ZONE NULL;

ALTER TABLE repair_requests
    ALTER COLUMN created_at SET DEFAULT CURRENT_TIMESTAMP;

UPDATE repair_requests
SET created_at = CURRENT_TIMESTAMP
WHERE created_at IS NULL;

ALTER TABLE repair_requests
    ALTER COLUMN created_at SET NOT NULL;
