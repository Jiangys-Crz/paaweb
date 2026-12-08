-- Run with psql -v ON_ERROR_STOP=1 before deploying the new backend.
-- Existing board IDs equal their original event IDs, preserving URLs and push clients.
-- Stop old application writers while running this transactional migration.
BEGIN;

CREATE TABLE IF NOT EXISTS public.external_board (
    board_id BIGSERIAL PRIMARY KEY,
    event_id BIGINT NOT NULL REFERENCES public.event(event_id) ON DELETE CASCADE,
    name VARCHAR(200) NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 200),
    is_external_open BOOLEAN DEFAULT FALSE,
    is_unfrozen BOOLEAN DEFAULT FALSE,
    actual_start_time TIMESTAMP,
    actual_end_time TIMESTAMP,
    freeze_time TIMESTAMP,
    medal_config TEXT,
    CONSTRAINT uk_external_board_event UNIQUE (board_id, event_id)
);
CREATE INDEX IF NOT EXISTS idx_external_board_event ON public.external_board(event_id);

DO $$
BEGIN
    -- This column is the migration marker: reruns never recreate deleted boards,
    -- overwrite renamed boards or reassign records belonging to newer boards.
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'submit_record' AND column_name = 'board_id'
    ) THEN
        LOCK TABLE public.event, public.event_problem, public.submit_record IN ACCESS EXCLUSIVE MODE;
        INSERT INTO public.external_board
            (board_id, event_id, name, is_external_open, is_unfrozen,
             actual_start_time, actual_end_time, freeze_time, medal_config)
        SELECT event_id, event_id, name, is_external_open, is_unfrozen,
               actual_start_time, actual_end_time, freeze_time, medal_config
        FROM public.event;

        ALTER TABLE public.event_problem ADD COLUMN board_id BIGINT;
        ALTER TABLE public.submit_record ADD COLUMN board_id BIGINT;
        UPDATE public.event_problem SET board_id = event_id;
        UPDATE public.submit_record SET board_id = event_id;
        ALTER TABLE public.event_problem ALTER COLUMN board_id SET NOT NULL;
        ALTER TABLE public.submit_record ALTER COLUMN board_id SET NOT NULL;
        ALTER TABLE public.event_problem ADD CONSTRAINT fk_event_problem_board
            FOREIGN KEY (board_id, event_id) REFERENCES public.external_board(board_id, event_id) ON DELETE CASCADE;
        ALTER TABLE public.submit_record ADD CONSTRAINT fk_submit_record_board
            FOREIGN KEY (board_id, event_id) REFERENCES public.external_board(board_id, event_id) ON DELETE CASCADE;

        -- Preserve record IDs, code, verdicts, problem IDs, and signup relationships.
        -- Start new board IDs above every legacy ID, including closed competitions.
        PERFORM setval(pg_get_serial_sequence('public.external_board', 'board_id'),
                      COALESCE((SELECT MAX(board_id) FROM public.external_board), 1),
                      EXISTS (SELECT 1 FROM public.external_board));
    END IF;
END $$;

DROP INDEX IF EXISTS public.idx_submit_record_rid_unique;
CREATE UNIQUE INDEX IF NOT EXISTS idx_submit_record_board_rid_unique
    ON public.submit_record(board_id, rid) WHERE rid IS NOT NULL AND rid != '';
CREATE INDEX IF NOT EXISTS idx_submit_record_board_time ON public.submit_record(board_id, submit_time);
CREATE INDEX IF NOT EXISTS idx_event_problem_board_display ON public.event_problem(board_id, display_id);

COMMIT;
