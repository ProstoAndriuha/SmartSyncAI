ALTER TABLE file_lock ADD COLUMN kind text NOT NULL DEFAULT 'manual'
    CHECK (kind IN ('manual', 'edit', 'autosave'));
