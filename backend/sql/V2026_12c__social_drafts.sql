-- V2026_12c: winner posts to Buffer (SocialDraftService) and "Announce my wins".
-- Run once in Supabase → SQL Editor, BEFORE deploying the backend that uses it.

-- The artist's setting. On for everyone; an artist turns it off in
-- Artist dashboard → Settings → Announce my wins.
ALTER TABLE users ADD COLUMN IF NOT EXISTS announce_wins BOOLEAN NOT NULL DEFAULT TRUE;

-- What the drafts job did with each award.
--   social_handled_at  when it was claimed or finished (NULL = not yet)
--   social_status      sending | sent | skipped | failed
--   social_error       Buffer's message when something went wrong
ALTER TABLE awards ADD COLUMN IF NOT EXISTS social_handled_at TIMESTAMPTZ;
ALTER TABLE awards ADD COLUMN IF NOT EXISTS social_status TEXT;
ALTER TABLE awards ADD COLUMN IF NOT EXISTS social_error TEXT;

-- Awards that already exist are not posted: only winners from the next race
-- close on get a Buffer post. (Admin → Announcements can still send any of
-- them by hand.)
UPDATE awards
SET social_handled_at = NOW(), social_status = 'skipped', social_error = 'Decided before winner posts were set up.'
WHERE social_handled_at IS NULL;

-- The job looks for unhandled recent awards every hour.
CREATE INDEX IF NOT EXISTS idx_awards_social_pending
    ON awards (created_at) WHERE social_handled_at IS NULL;
