ALTER TABLE qq_bot_moderation_log
    ADD COLUMN IF NOT EXISTS sender_username varchar(128),
    ADD COLUMN IF NOT EXISTS member_nickname varchar(128);
