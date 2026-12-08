CREATE TABLE IF NOT EXISTS public.external_board_public_contest_account (
    board_id BIGINT NOT NULL REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    scope VARCHAR(8) NOT NULL CHECK (scope IN ('team', 'personal')),
    item_id BIGINT NOT NULL,
    account VARCHAR(200) NOT NULL CHECK (length(trim(account)) > 0),
    source_reference TEXT NOT NULL,
    PRIMARY KEY (board_id, scope, item_id),
    UNIQUE (board_id, scope, account)
);
