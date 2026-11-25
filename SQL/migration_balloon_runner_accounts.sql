BEGIN;

ALTER TABLE public.external_board_balloon_runner ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

CREATE UNIQUE INDEX IF NOT EXISTS uq_balloon_runner_active_username
    ON public.external_board_balloon_runner(board_id, username) WHERE deleted_at IS NULL;

ALTER TABLE public.external_board_balloon_runner
    DROP CONSTRAINT IF EXISTS external_board_balloon_runner_board_id_username_key;

COMMIT;
