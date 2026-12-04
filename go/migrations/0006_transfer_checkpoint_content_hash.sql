-- Record the SHA-256 of completed transfer content so a same-size
-- tampered/corrupted .part file can be detected before publishing.
-- Existing rows default to '' meaning "unverified" (recomputed on use).
ALTER TABLE transfer_checkpoints ADD COLUMN content_sha256 TEXT NOT NULL DEFAULT '';
