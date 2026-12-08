-- Run without an enclosing transaction so writes can continue during each build.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_users_login_email
    ON public.users (LOWER(email));

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notification_receiver_time
    ON public.notification (receiver_id, create_time DESC);

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notification_receiver_read
    ON public.notification (receiver_id, is_read);

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notice_time
    ON public.notice (create_time DESC);

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notice_type_time
    ON public.notice (type, create_time DESC);
