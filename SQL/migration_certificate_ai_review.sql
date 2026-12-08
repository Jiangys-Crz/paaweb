ALTER TABLE certificate_verify
    ADD COLUMN IF NOT EXISTS ai_review_status varchar(16),
    ADD COLUMN IF NOT EXISTS ai_review_reason text,
    ADD COLUMN IF NOT EXISTS ai_image_hash char(64),
    ADD COLUMN IF NOT EXISTS ai_printed_event varchar(500),
    ADD COLUMN IF NOT EXISTS ai_review_token uuid,
    ADD COLUMN IF NOT EXISTS ai_review_started timestamptz;
CREATE INDEX IF NOT EXISTS certificate_ai_pending ON certificate_verify (certificate_verify_id)
    WHERE status = 'pending' AND (ai_review_status IS NULL OR ai_review_status IN ('queued', 'processing'));
CREATE INDEX IF NOT EXISTS certificate_approved_owner ON certificate_verify (user_id)
    WHERE status = 'approved';
