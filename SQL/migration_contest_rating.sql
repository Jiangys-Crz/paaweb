BEGIN;
ALTER TABLE public.rating_composition ADD COLUMN IF NOT EXISTS max_rating integer NOT NULL DEFAULT 0;
ALTER TABLE public.rating_composition ADD COLUMN IF NOT EXISTS rated_count integer NOT NULL DEFAULT 0;
CREATE TABLE IF NOT EXISTS public.rating_board_result (
    board_id bigint NOT NULL REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    user_id bigint NOT NULL REFERENCES public.users(user_id) ON DELETE CASCADE,
    group_name text NOT NULL,
    contest_name text NOT NULL,
    ended_at timestamp without time zone NOT NULL,
    contest_rank numeric NOT NULL,
    participants integer NOT NULL,
    old_rating integer NOT NULL,
    new_rating integer NOT NULL,
    internal_rating integer NOT NULL,
    rated_count integer NOT NULL,
    max_rating integer NOT NULL,
    PRIMARY KEY(board_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_rating_board_result_user_time ON public.rating_board_result(user_id, ended_at, board_id);
COMMIT;
