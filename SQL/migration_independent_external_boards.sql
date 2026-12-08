-- Run before updating the application. Existing boards keep their original
-- IDs, event associations, names, problems, submissions and public URLs.
BEGIN;

ALTER TABLE public.external_board
    ALTER COLUMN event_id DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS type VARCHAR(50),
    ADD COLUMN IF NOT EXISTS is_team SMALLINT;
ALTER TABLE public.event_problem ALTER COLUMN event_id DROP NOT NULL;
ALTER TABLE public.submit_record ALTER COLUMN event_id DROP NOT NULL;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.external_board'::regclass AND conname = 'ck_external_board_registration') THEN
        ALTER TABLE public.external_board
            ADD CONSTRAINT ck_external_board_registration CHECK (
                (event_id IS NOT NULL AND type IS NULL AND is_team IS NULL)
                OR (event_id IS NULL AND type IS NOT NULL AND type IN ('XCPC', 'GPLT', 'LANQIAO')
                    AND is_team IS NOT NULL AND is_team IN (0, 1))
            );
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.event_problem'::regclass AND conname = 'fk_event_problem_board_id') THEN
        ALTER TABLE public.event_problem ADD CONSTRAINT fk_event_problem_board_id
            FOREIGN KEY (board_id) REFERENCES public.external_board(board_id) ON DELETE CASCADE NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.submit_record'::regclass AND conname = 'fk_submit_record_board_id') THEN
        ALTER TABLE public.submit_record ADD CONSTRAINT fk_submit_record_board_id
            FOREIGN KEY (board_id) REFERENCES public.external_board(board_id) ON DELETE CASCADE NOT VALID;
    END IF;
END $$;

-- The original composite FKs continue to verify non-null event IDs.
-- This trigger fills the gap left by a composite FK with a null event ID.
CREATE OR REPLACE FUNCTION public.check_external_board_child_registration()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.external_board WHERE board_id = NEW.board_id AND event_id IS NOT NULL) THEN
        RAISE EXCEPTION 'Registration event is required for board %', NEW.board_id USING ERRCODE = '23503';
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_event_problem_board_registration ON public.event_problem;
CREATE TRIGGER trg_event_problem_board_registration
    BEFORE INSERT OR UPDATE OF board_id, event_id ON public.event_problem
    FOR EACH ROW WHEN (NEW.event_id IS NULL)
    EXECUTE FUNCTION public.check_external_board_child_registration();

DROP TRIGGER IF EXISTS trg_submit_record_board_registration ON public.submit_record;
CREATE TRIGGER trg_submit_record_board_registration
    BEFORE INSERT OR UPDATE OF board_id, event_id ON public.submit_record
    FOR EACH ROW WHEN (NEW.event_id IS NULL)
    EXECUTE FUNCTION public.check_external_board_child_registration();

-- Registration is selected at creation. Keep the association stable so an
-- existing event-less child cannot be implicitly moved into a registration.
CREATE OR REPLACE FUNCTION public.prevent_external_board_registration_change()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Cannot change the registration event of board %', OLD.board_id USING ERRCODE = '23514';
END;
$$;

DROP TRIGGER IF EXISTS trg_external_board_registration_immutable ON public.external_board;
CREATE TRIGGER trg_external_board_registration_immutable
    BEFORE UPDATE OF event_id ON public.external_board
    FOR EACH ROW WHEN (NEW.event_id IS DISTINCT FROM OLD.event_id)
    EXECUTE FUNCTION public.prevent_external_board_registration_change();

COMMIT;

-- The old composite FKs already cover every pre-migration row. Validate the
-- new direct FKs after releasing the schema-change locks on the large tables.
ALTER TABLE public.event_problem VALIDATE CONSTRAINT fk_event_problem_board_id;
ALTER TABLE public.submit_record VALIDATE CONSTRAINT fk_submit_record_board_id;
