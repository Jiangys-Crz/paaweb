BEGIN;

-- The official API uses an opaque group OpenID in place of the numeric group number.
ALTER TABLE qq_bot_delivery ALTER COLUMN group_id TYPE VARCHAR(128);

COMMIT;
