CREATE TABLE IF NOT EXISTS qq_bot_group_policy (
    app_id varchar(32) NOT NULL,
    group_id varchar(128) NOT NULL,
    join_enabled boolean NOT NULL DEFAULT false,
    join_policy text NOT NULL DEFAULT '',
    recall_enabled boolean NOT NULL DEFAULT false,
    allowed_groups text[] NOT NULL DEFAULT '{}',
    PRIMARY KEY (app_id, group_id)
);

CREATE TABLE IF NOT EXISTS qq_bot_moderation_log (
    id bigserial PRIMARY KEY,
    app_id varchar(32) NOT NULL,
    group_id varchar(128) NOT NULL,
    user_id varchar(128) NOT NULL,
    kind varchar(10) NOT NULL,
    event_key char(64) NOT NULL,
    outcome varchar(12) NOT NULL DEFAULT 'pending',
    reason varchar(300) NOT NULL DEFAULT '',
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (app_id, group_id, kind, event_key)
);
CREATE INDEX IF NOT EXISTS qq_bot_moderation_recent ON qq_bot_moderation_log (app_id, id DESC);
