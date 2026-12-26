-- V2026_12o: the waitlist keeps each person's ZIP.
-- Run by hand in Supabase BEFORE deploying the backend. Safe to run twice.
-- Blank for entries made before this.

ALTER TABLE pre_registrations ADD COLUMN IF NOT EXISTS zip_code VARCHAR(5);

SELECT count(*) AS waitlist_zip_column
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name = 'pre_registrations' AND column_name = 'zip_code';
