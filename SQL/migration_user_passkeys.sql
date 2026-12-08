CREATE TABLE IF NOT EXISTS user_passkey_handle (
    user_id bigint PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    handle bytea NOT NULL UNIQUE CHECK (octet_length(handle) = 32)
);
CREATE TABLE IF NOT EXISTS user_passkey (
    id uuid PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES user_passkey_handle(user_id) ON DELETE CASCADE,
    credential_id bytea NOT NULL UNIQUE,
    public_key_cose bytea NOT NULL,
    signature_count bigint NOT NULL,
    backup_eligible boolean NOT NULL,
    backed_up boolean NOT NULL,
    name varchar(64) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT NOW(),
    last_used_at timestamptz
);
CREATE INDEX IF NOT EXISTS idx_user_passkey_owner ON user_passkey(user_id);
CREATE TABLE IF NOT EXISTS user_passkey_challenge (
    id uuid PRIMARY KEY,
    session_hash bytea NOT NULL,
    operation varchar(8) NOT NULL,
    owner_id bigint REFERENCES users(user_id) ON DELETE CASCADE,
    options_json text NOT NULL,
    expires_at timestamptz NOT NULL,
    UNIQUE(session_hash,operation)
);
CREATE INDEX IF NOT EXISTS idx_user_passkey_expiration ON user_passkey_challenge(expires_at);
