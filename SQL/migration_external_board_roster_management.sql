-- Import metadata and eligibility belong to each external board.
-- Existing roster entries keep their previous official, ranked behavior.
BEGIN;

ALTER TABLE public.external_board_participant
    ADD COLUMN IF NOT EXISTS participant_type VARCHAR(100) NOT NULL DEFAULT 'official';
ALTER TABLE public.external_board_participant
    ADD COLUMN IF NOT EXISTS ranked BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE public.external_board_participant
    ADD COLUMN IF NOT EXISTS advisor VARCHAR(255);

COMMENT ON COLUMN public.external_board_participant.advisor
    IS '外榜导入名单中的指导老师；团队名单同一队伍各成员应填写一致';

ALTER TABLE public.external_board_award_group_member
    ADD COLUMN IF NOT EXISTS is_ranking BOOLEAN NOT NULL DEFAULT TRUE;

-- Keep member-bound submissions attached when a re-import changes their team.
ALTER TABLE public.submit_record
    DROP CONSTRAINT IF EXISTS fk_submit_board_member;
ALTER TABLE public.submit_record
    ADD CONSTRAINT fk_submit_board_member
    FOREIGN KEY (external_participant_id, external_member_id)
    REFERENCES public.external_board_participant_member (participant_id, member_id)
    ON UPDATE CASCADE ON DELETE CASCADE;

COMMIT;
