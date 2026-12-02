-- V2026_12a__motion_covers.sql
--
-- Motion covers: a short muted loop (3-8 s, 720x1280 MP4) that plays in
-- place of a song's cover art while that song plays (MotionCoverService).
--
--   motion_url          where the loop is stored (cdn.unismusic.com/motion/...).
--                       NULL = the song has no motion cover.
--   motion_duration_ms  the loop's length as stored, after trimming and seam
--                       smoothing. The player uses it with the song's bpm to
--                       keep the loop in time with the music.
--   motion_updated_at   when the current loop was added.
--
-- One loop per song. Replacing a loop deletes the old file; removing a song
-- hides its loop with the audio and artwork, and the 30-day purge deletes it
-- (RemovedMediaPurgeScheduler).
--
-- Run once in the Supabase SQL editor before deploying the backend.
-- Safe to run twice.

ALTER TABLE songs ADD COLUMN IF NOT EXISTS motion_url          TEXT;
ALTER TABLE songs ADD COLUMN IF NOT EXISTS motion_duration_ms  INTEGER;
ALTER TABLE songs ADD COLUMN IF NOT EXISTS motion_updated_at   TIMESTAMP;

-- The purge job looks for removed songs that still hold any file.
CREATE INDEX IF NOT EXISTS idx_songs_motion_removed
    ON songs (deleted_at)
    WHERE deleted_at IS NOT NULL AND motion_url IS NOT NULL;
