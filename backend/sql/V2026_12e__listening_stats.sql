-- V2026_12e__listening_stats.sql
--
-- Your stats (weekly listening stats) and Rewind (the year-end recap).
-- Two new tables. Nothing existing changes.
--
--   listen_time    how many seconds a listener actually heard each song, per
--                  New York day. The web player's ListenMeter adds to it once
--                  per song (when the song changes, or the tab closes).
--                  Used only by ListeningStatsService. Plays, points, races,
--                  payouts and Day ones never read it.
--
--   stats_hidden   songs and artists a listener hid from their own stats
--                  ("Hide from my stats"). Only their stats and Rewind skip
--                  them; the plays still count everywhere else.
--
-- Run once in the Supabase SQL editor before deploying the backend.
-- Safe to run twice.

CREATE TABLE IF NOT EXISTS listen_time (
    user_id    UUID      NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    song_id    UUID      NOT NULL REFERENCES songs(song_id) ON DELETE CASCADE,
    day        DATE      NOT NULL,
    seconds    INTEGER   NOT NULL DEFAULT 0 CHECK (seconds >= 0),
    updated_at TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, song_id, day)
);

CREATE INDEX IF NOT EXISTS idx_listen_time_user_day ON listen_time (user_id, day);

CREATE TABLE IF NOT EXISTS stats_hidden (
    user_id     UUID        NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    target_type VARCHAR(10) NOT NULL CHECK (target_type IN ('song', 'artist')),
    target_id   UUID        NOT NULL,
    created_at  TIMESTAMP   NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, target_type, target_id)
);
