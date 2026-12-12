-- V2026_12h__listener_profile.sql
--
-- The listener profile redesign (Dec 2026).
--
--   profile_top_four   up to four songs a listener pins to their profile
--                      ("Top four"). Position 1..4, left to right. Pinned from
--                      any song's menu, reordered or removed on their own
--                      profile. Read only by ListenerProfileService.
--
--   users.show_top_four   Settings › Privacy › "Show my top four". Off = the
--                      section is hidden from everyone else (the owner still
--                      sees it on their own profile, marked hidden). On by
--                      default.
--
-- Run once in the Supabase SQL editor before deploying the backend.
-- Safe to run twice.

CREATE TABLE IF NOT EXISTS profile_top_four (
    user_id    UUID      NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    position   SMALLINT  NOT NULL CHECK (position BETWEEN 1 AND 4),
    song_id    UUID      NOT NULL REFERENCES songs(song_id) ON DELETE CASCADE,
    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, position),
    UNIQUE (user_id, song_id)
);

ALTER TABLE users ADD COLUMN IF NOT EXISTS show_top_four BOOLEAN NOT NULL DEFAULT TRUE;

-- The profile's "Playlists" shelf: a person's public playlists.
CREATE INDEX IF NOT EXISTS idx_playlist_created_by_public
    ON playlist (created_by)
    WHERE visibility = 'public' AND deleted_at IS NULL;
