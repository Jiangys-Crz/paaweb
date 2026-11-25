BEGIN;

-- 新字段记录同一份认证申请已开始的 AI 审核次数。
ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS identity_review_attempts smallint DEFAULT 0 NOT NULL;

COMMIT;
