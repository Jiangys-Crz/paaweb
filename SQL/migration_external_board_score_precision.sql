BEGIN;

ALTER TABLE public.submit_record ALTER COLUMN score TYPE NUMERIC USING score::numeric;
ALTER TABLE public.submit_record ADD COLUMN IF NOT EXISTS raw_score NUMERIC;
ALTER TABLE public.submit_record ADD COLUMN IF NOT EXISTS raw_max_score NUMERIC;

COMMIT;
