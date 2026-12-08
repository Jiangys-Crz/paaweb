BEGIN;

ALTER TABLE public.external_board ADD COLUMN IF NOT EXISTS score_precision SMALLINT;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.external_board'::regclass AND conname = 'ck_external_board_score_precision') THEN
        ALTER TABLE public.external_board ADD CONSTRAINT ck_external_board_score_precision
            CHECK (score_precision IN (0, 2));
    END IF;
END $$;

COMMIT;
