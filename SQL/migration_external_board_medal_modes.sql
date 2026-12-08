ALTER TABLE public.external_board_award_group
    ADD COLUMN IF NOT EXISTS proportional_medals BOOLEAN NOT NULL DEFAULT FALSE;
