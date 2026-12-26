-- V2026_12m: each member's home ZIP, and the Uptown/Downtown map line moved to 125th St.
-- Run by hand in Supabase BEFORE deploying the backend. Safe to run twice.

BEGIN;

-- Blank for everyone who joined before this. They are asked once in the app.
ALTER TABLE users ADD COLUMN IF NOT EXISTS zip_code VARCHAR(5);
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_zip_code_check;
ALTER TABLE users ADD CONSTRAINT users_zip_code_check CHECK (zip_code ~ '^[0-9]{5}$');
CREATE INDEX IF NOT EXISTS idx_users_zip_code ON users (zip_code) WHERE zip_code IS NOT NULL;

-- Sign-up has always split Harlem at 125th St. The map drew the line near 130th.
UPDATE jurisdictions
SET polygon = '{"type":"Polygon","coordinates":[[[-73.9594,40.8164],[-73.9334,40.8029],[-73.932,40.829],[-73.95,40.831],[-73.9594,40.8164]]]}'
WHERE jurisdiction_id = '52740de0-e4e9-4c9e-b68e-1e170f6788c4' AND name = 'Uptown Harlem';

UPDATE jurisdictions
SET polygon = '{"type":"Polygon","coordinates":[[[-73.968,40.803],[-73.958,40.7997],[-73.953,40.7855],[-73.934,40.792],[-73.9334,40.8029],[-73.9594,40.8164],[-73.968,40.803]]]}'
WHERE jurisdiction_id = '4b09eaa2-03bc-4778-b7c2-db8b42c9e732' AND name = 'Downtown Harlem';

COMMIT;

SELECT
  (SELECT count(*) FROM information_schema.columns
   WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'zip_code') AS zip_column,
  (SELECT count(*) FROM jurisdictions
   WHERE name IN ('Uptown Harlem', 'Downtown Harlem') AND polygon::text LIKE '%40.8164%') AS areas_on_125th;
