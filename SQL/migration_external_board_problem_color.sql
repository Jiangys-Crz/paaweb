ALTER TABLE public.event_problem
    ADD COLUMN IF NOT EXISTS source_color VARCHAR(7) CHECK (source_color ~ '^#[0-9A-Fa-f]{6}$');
