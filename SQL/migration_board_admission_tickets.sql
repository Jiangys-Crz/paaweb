BEGIN;

CREATE TABLE IF NOT EXISTS public.external_board_admission_setting (
    board_id bigint PRIMARY KEY REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    download_open boolean NOT NULL DEFAULT false
);

CREATE TABLE IF NOT EXISTS public.external_board_admission_credential (
    board_id bigint NOT NULL REFERENCES public.external_board(board_id) ON DELETE CASCADE,
    personal_signup_id bigint REFERENCES public.signup_personal(signup_id) ON DELETE CASCADE,
    team_signup_id bigint REFERENCES public.signup_team(signup_id) ON DELETE CASCADE,
    team_detail_id bigint REFERENCES public.signup_team_detail(detail_id) ON DELETE CASCADE,
    contest_account varchar(200) NOT NULL CHECK (btrim(contest_account) <> ''),
    contest_password varchar(255) NOT NULL CHECK (btrim(contest_password) <> ''),
    seat_number varchar(255) NOT NULL CHECK (btrim(seat_number) <> ''),
    CONSTRAINT board_admission_credential_owner CHECK (
        (personal_signup_id IS NOT NULL AND team_signup_id IS NULL AND team_detail_id IS NULL)
        OR (personal_signup_id IS NULL AND team_signup_id IS NOT NULL)
    ),
    UNIQUE NULLS NOT DISTINCT (board_id, personal_signup_id, team_signup_id, team_detail_id),
    UNIQUE (board_id, contest_account)
);

COMMIT;
