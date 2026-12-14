-- V2026_12i__comment_moments.sql
--
-- Moments (Dec 2026, Now Playing redesign).
--
--   comments.position_seconds   the second of the song a comment was written
--                               at, when the listener had Moments switched on
--                               in Now Playing. Null for every older comment,
--                               every reply and every video comment. The
--                               player pins these on the song's waveform and
--                               shows each one under the cover when the song
--                               reaches it.
--
-- Run once in the Supabase SQL editor before deploying the backend.
-- Safe to run twice.

ALTER TABLE comments ADD COLUMN IF NOT EXISTS position_seconds INTEGER;

ALTER TABLE comments DROP CONSTRAINT IF EXISTS comments_position_seconds_check;
ALTER TABLE comments ADD CONSTRAINT comments_position_seconds_check
    CHECK (position_seconds IS NULL OR position_seconds >= 0);
