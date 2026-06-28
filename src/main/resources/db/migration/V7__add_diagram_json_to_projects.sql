-- Flyway migration to add diagram_json JSONB column and drop separate tables
ALTER TABLE projects ADD COLUMN IF NOT EXISTS diagram_json JSONB;
DROP TABLE IF EXISTS edges CASCADE;
DROP TABLE IF EXISTS nodes CASCADE;
