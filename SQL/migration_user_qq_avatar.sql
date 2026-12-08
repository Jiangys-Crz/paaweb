ALTER TABLE users
    ADD COLUMN IF NOT EXISTS qq_number varchar(12),
    ADD COLUMN IF NOT EXISTS avatar_source varchar(10) NOT NULL DEFAULT 'upload';
