BEGIN;

CREATE TABLE IF NOT EXISTS public.external_board_reaction (
    submission_id BIGINT PRIMARY KEY REFERENCES public.submit_record(submit_record_id) ON DELETE CASCADE,
    object_id UUID NOT NULL
);

CREATE TABLE IF NOT EXISTS public.external_board_balloon_runner (
    runner_id BIGSERIAL PRIMARY KEY,
    board_id BIGINT NOT NULL REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    username VARCHAR(64) NOT NULL,
    display_name VARCHAR(100) NOT NULL,
    password_hash VARCHAR(60) NOT NULL,
    UNIQUE (board_id, username),
    UNIQUE (board_id, runner_id)
);

CREATE TABLE IF NOT EXISTS public.external_board_balloon_session (
    token_hash CHAR(64) PRIMARY KEY,
    board_id BIGINT NOT NULL,
    runner_id BIGINT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (board_id, runner_id) REFERENCES public.external_board_balloon_runner(board_id, runner_id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_balloon_session_runner ON public.external_board_balloon_session(board_id, runner_id);

CREATE TABLE IF NOT EXISTS public.external_board_balloon_color (
    board_id BIGINT NOT NULL REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    problem_id VARCHAR(10) NOT NULL,
    color VARCHAR(7) NOT NULL CHECK (color ~ '^#[0-9a-fA-F]{6}$'),
    PRIMARY KEY (board_id, problem_id)
);

CREATE TABLE IF NOT EXISTS public.external_board_balloon_delivery (
    board_id BIGINT NOT NULL,
    participant_id BIGINT NOT NULL,
    problem_id VARCHAR(50) NOT NULL,
    submission_id BIGINT NOT NULL REFERENCES public.submit_record(submit_record_id) ON DELETE CASCADE,
    runner_id BIGINT NOT NULL,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    PRIMARY KEY (board_id, participant_id, problem_id),
    UNIQUE (board_id, submission_id),
    FOREIGN KEY (board_id, runner_id) REFERENCES public.external_board_balloon_runner(board_id, runner_id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_balloon_delivery_runner ON public.external_board_balloon_delivery(board_id, runner_id);

COMMIT;
