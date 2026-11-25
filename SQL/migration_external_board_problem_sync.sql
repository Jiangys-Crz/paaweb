BEGIN;

ALTER TABLE public.event_problem ADD COLUMN IF NOT EXISTS source_problem_id VARCHAR(200);
ALTER TABLE public.event_problem ADD COLUMN IF NOT EXISTS active BOOLEAN NOT NULL DEFAULT TRUE;
CREATE UNIQUE INDEX IF NOT EXISTS idx_board_problem_source
    ON public.event_problem(board_id, source_problem_id) WHERE source_problem_id IS NOT NULL;

ALTER TABLE public.submit_record ADD COLUMN IF NOT EXISTS problem_relation_id BIGINT;
UPDATE public.submit_record s SET problem_relation_id = p.relation_id, problem_name = ep.problem
FROM (
    SELECT board_id, display_id, MIN(relation_id) AS relation_id
    FROM public.event_problem WHERE active GROUP BY board_id, display_id
) p JOIN public.event_problem ep ON ep.relation_id = p.relation_id
WHERE s.problem_relation_id IS NULL AND s.board_id = p.board_id AND s.problem_id = p.display_id;
CREATE INDEX IF NOT EXISTS idx_board_submission_problem
    ON public.submit_record(board_id, problem_relation_id);

-- Preserve the color and delivery history when a display number is renamed or reused.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema = 'public' AND table_name = 'external_board_balloon_color' AND column_name = 'problem_id') THEN
        ALTER TABLE public.external_board_balloon_color ADD COLUMN problem_relation_id BIGINT;
        UPDATE public.external_board_balloon_color c SET problem_relation_id = (
            SELECT MIN(p.relation_id) FROM public.event_problem p
            WHERE p.board_id = c.board_id AND p.display_id = c.problem_id AND p.active
        );
        ALTER TABLE public.external_board_balloon_color DROP CONSTRAINT external_board_balloon_color_pkey;
        ALTER TABLE public.external_board_balloon_color DROP COLUMN problem_id;
        ALTER TABLE public.external_board_balloon_color ADD PRIMARY KEY (board_id, problem_relation_id);
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema = 'public' AND table_name = 'external_board_balloon_delivery' AND column_name = 'problem_id') THEN
        ALTER TABLE public.external_board_balloon_delivery ADD COLUMN problem_relation_id BIGINT;
        UPDATE public.external_board_balloon_delivery d SET problem_relation_id = (
            SELECT MIN(p.relation_id) FROM public.event_problem p
            WHERE p.board_id = d.board_id AND p.display_id = d.problem_id AND p.active
        );
        ALTER TABLE public.external_board_balloon_delivery DROP CONSTRAINT external_board_balloon_delivery_pkey;
        ALTER TABLE public.external_board_balloon_delivery DROP COLUMN problem_id;
        ALTER TABLE public.external_board_balloon_delivery ADD PRIMARY KEY (board_id, participant_id, problem_relation_id);
    END IF;
END $$;

COMMIT;
