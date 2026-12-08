ALTER TABLE public.external_board ADD COLUMN IF NOT EXISTS rating_enabled BOOLEAN;

CREATE TABLE IF NOT EXISTS public.external_board_rating_staff (
    board_id BIGINT NOT NULL REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES public.users(user_id) ON DELETE CASCADE,
    role VARCHAR(6) NOT NULL CHECK (role IN ('setter', 'tester')),
    PRIMARY KEY (board_id, user_id, role)
);

CREATE INDEX IF NOT EXISTS idx_external_board_rating_staff_user
    ON public.external_board_rating_staff(user_id);
