ALTER TABLE upload_sessions ADD COLUMN updated_at TEXT;
UPDATE upload_sessions SET updated_at = created_at WHERE updated_at IS NULL;
