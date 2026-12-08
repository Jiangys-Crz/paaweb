ALTER TABLE public.external_board
    ADD COLUMN IF NOT EXISTS practice_url VARCHAR(2048);
