ALTER TABLE file_items ADD COLUMN trashed_by_parent_id TEXT;

CREATE INDEX IF NOT EXISTS idx_file_items_trashed_by_parent
    ON file_items(owner_id, trashed_by_parent_id);
