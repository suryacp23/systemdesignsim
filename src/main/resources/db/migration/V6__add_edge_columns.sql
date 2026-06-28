-- Flyway migration to add edge properties for handles and style type
ALTER TABLE edges ADD COLUMN IF NOT EXISTS source_handle VARCHAR(50);
ALTER TABLE edges ADD COLUMN IF NOT EXISTS target_handle VARCHAR(50);
ALTER TABLE edges ADD COLUMN IF NOT EXISTS type VARCHAR(50);
