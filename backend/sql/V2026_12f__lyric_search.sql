-- ─────────────────────────────────────────────────────────────────────────────
-- V2026_12f — Find a song by a line of its lyrics
--
-- HAND-APPLIED in the Supabase SQL editor. Safe to run more than once.
-- Run it BEFORE deploying the backend that calls unis_lyric_norm()
-- (service/LyricSearchService.java, GET /api/v1/search/lyrics).
--
-- Adds nothing to any table and changes no data:
--   • unis_lyric_norm(text): lyrics in a form that's easy to match. Lower case,
--     apostrophes dropped (don't → dont), every other run of punctuation or
--     line breaks turned into one space. "Corner store, still OPEN\nlate"
--     becomes "corner store still open late". LyricSearchService.norm() in
--     Java does exactly the same to what people type.
--   • A trigram index on that form of songs.lyrics, so a search for a line is
--     a quick index lookup instead of reading every song's lyrics.
--
-- pg_trgm is the extension the existing search functions already rely on;
-- CREATE EXTENSION IF NOT EXISTS does nothing when it's already on.
-- ─────────────────────────────────────────────────────────────────────────────

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE OR REPLACE FUNCTION unis_lyric_norm(t TEXT)
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
PARALLEL SAFE
AS $$
  SELECT btrim(
           regexp_replace(
             regexp_replace(lower(coalesce(t, '')), '[''’`]', '', 'g'),
             '[^[:alnum:]]+', ' ', 'g'
           )
         )
$$;

CREATE INDEX IF NOT EXISTS idx_songs_lyrics_norm_trgm
  ON songs USING gin (unis_lyric_norm(lyrics) gin_trgm_ops)
  WHERE deleted_at IS NULL AND lyrics IS NOT NULL;

-- Checks (optional):
--   SELECT unis_lyric_norm('Corner store, still OPEN' || chr(10) || 'don''t stop');
--     → corner store still open dont stop
--   SELECT song_id, title FROM songs
--    WHERE deleted_at IS NULL AND lyrics IS NOT NULL
--      AND unis_lyric_norm(lyrics) LIKE '%still open%' LIMIT 5;
