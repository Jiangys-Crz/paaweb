ALTER TABLE public.external_board_admission_setting
    ADD COLUMN IF NOT EXISTS rules text;
