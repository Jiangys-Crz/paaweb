-- Assign existing external boards to an academic year before updating the application.
BEGIN;
SET LOCAL TIME ZONE 'Asia/Shanghai';

ALTER TABLE public.external_board ADD COLUMN IF NOT EXISTS season VARCHAR(9);

WITH board_dates AS (
    SELECT b.board_id, COALESCE(b.actual_start_time, e.event_start, b.actual_end_time, CURRENT_DATE::timestamp)::date AS contest_date
    FROM public.external_board b
    LEFT JOIN public.event e USING (event_id)
    WHERE b.season IS NULL
), term_seasons AS (
    SELECT t.term_id, t.start_time, t.end_time,
           substring(t.term_name FROM '^([1-9][0-9]{3}-[1-9][0-9]{3})(?:-[12])?$') AS season
    FROM public.term t
), board_seasons AS (
    SELECT b.board_id, COALESCE(t.season, format('%s-%s', fallback.start_year, fallback.start_year + 1)) AS season
    FROM board_dates b
    CROSS JOIN LATERAL (
        SELECT extract(year FROM b.contest_date)::integer
             - CASE WHEN extract(month FROM b.contest_date) < 9 THEN 1 ELSE 0 END AS start_year
    ) fallback
    LEFT JOIN LATERAL (
        SELECT term_seasons.season
        FROM term_seasons
        WHERE b.contest_date BETWEEN start_time AND end_time
          AND substring(season FROM 6 FOR 4)::integer = substring(season FROM 1 FOR 4)::integer + 1
        ORDER BY start_time DESC, term_id DESC
        LIMIT 1
    ) t ON true
)
UPDATE public.external_board b SET season = s.season
FROM board_seasons s WHERE s.board_id = b.board_id AND b.season IS NULL;

ALTER TABLE public.external_board ALTER COLUMN season SET NOT NULL;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.external_board'::regclass AND conname = 'ck_external_board_season') THEN
        ALTER TABLE public.external_board ADD CONSTRAINT ck_external_board_season CHECK (
            CASE WHEN season ~ '^[1-9][0-9]{3}-[1-9][0-9]{3}$'
                THEN substring(season FROM 6 FOR 4)::integer = substring(season FROM 1 FOR 4)::integer + 1
                ELSE FALSE
            END
        );
    END IF;
END $$;

COMMIT;
