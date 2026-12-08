BEGIN;

CREATE TABLE IF NOT EXISTS qq_bot_identity (
    app_id VARCHAR(32) NOT NULL,
    kind VARCHAR(5) NOT NULL CHECK (kind IN ('group', 'user')),
    open_id VARCHAR(128) NOT NULL,
    official_name VARCHAR(128),
    name_updated_at TIMESTAMPTZ,
    alias VARCHAR(128),
    last_seen_at TIMESTAMPTZ,
    active BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (app_id, kind, open_id)
);
CREATE INDEX IF NOT EXISTS qq_bot_identity_recent ON qq_bot_identity
    (app_id, kind, last_seen_at DESC NULLS LAST) WHERE active;

CREATE TABLE IF NOT EXISTS qq_bot_member_card (
    app_id VARCHAR(32) NOT NULL,
    group_id VARCHAR(128) NOT NULL,
    user_id VARCHAR(128) NOT NULL,
    member_nickname VARCHAR(128) NOT NULL,
    seen_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (app_id, group_id, user_id)
);
CREATE INDEX IF NOT EXISTS qq_bot_member_card_by_user ON qq_bot_member_card
    (app_id, user_id, seen_at DESC, group_id);

COMMIT;
