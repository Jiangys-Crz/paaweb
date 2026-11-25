BEGIN;

-- 系统执行的实名认证审核没有管理员 ID，原有的人工审核外键约束仍适用。
ALTER TABLE public.audit_records ALTER COLUMN user_id DROP NOT NULL;

ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS identity_submitted_at timestamp without time zone,
    ADD COLUMN IF NOT EXISTS identity_review_available_at timestamp without time zone,
    ADD COLUMN IF NOT EXISTS identity_review_token varchar(36);

CREATE INDEX IF NOT EXISTS idx_users_identity_review_available ON public.users(identity_review_available_at, user_id)
    WHERE account_status = 'pending' AND role = 'student' AND identity_review_available_at IS NOT NULL;

COMMIT;
