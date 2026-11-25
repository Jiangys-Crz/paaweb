-- Positive IDs identify system participants, and zero identifies the cover.
-- Negative IDs identify imported participants and must belong to the same board.
BEGIN;

ALTER TABLE public.external_board_photo
    ADD COLUMN IF NOT EXISTS external_participant_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN participant_id < 0 THEN -participant_id END
    ) STORED;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.external_board_photo'::regclass AND conname = 'fk_board_photo_roster_participant') THEN
        ALTER TABLE public.external_board_photo ADD CONSTRAINT fk_board_photo_roster_participant
            FOREIGN KEY (board_id, external_participant_id)
            REFERENCES public.external_board_participant(board_id, participant_id) ON DELETE CASCADE;
    END IF;
END $$;

ALTER TABLE public.external_board_photo
    DROP CONSTRAINT IF EXISTS external_board_photo_participant_id_check;

COMMIT;
